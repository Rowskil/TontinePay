package com.example.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.data.AppUpdateHelper
import com.example.data.GeminiVisionService
import com.example.data.SessionManager
import com.example.data.TontineRepository
import com.example.data.db.AppDatabase
import com.example.model.*
import com.example.service.TontineNotificationSyncJob
import com.example.ui.theme.AccentTheme
import com.example.ui.theme.DisplayMode
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

sealed interface OcrScanUiState {
    object Idle : OcrScanUiState
    data class Scanning(val stepMessage: String) : OcrScanUiState
    data class Success(val data: ExtractedReceiptData) : OcrScanUiState
    data class DuplicateError(val txnId: String, val message: String) : OcrScanUiState
    data class GeneralError(val message: String) : OcrScanUiState
}

data class MemberCotisationStatus(
    val member: TontineMember,
    val status: CotisationStatus,
    val transaction: Transaction? = null,
    val amountDue: Double = 0.0,
    val penaltyFee: Double = 0.0,
    val isCurrentBeneficiary: Boolean = false,
    val isNextBeneficiary: Boolean = false
)

class TontineViewModel @JvmOverloads constructor(
    application: Application,
    private val repository: TontineRepository = TontineRepository(
        database = try { AppDatabase.getDatabase(application) } catch (e: Exception) { null },
        firestore = try {
            FirebaseApp.initializeApp(application)
            val dbId = application.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(FirebaseApp.getInstance(), dbId)
        } catch (e: Exception) {
            try { FirebaseFirestore.getInstance() } catch (e2: Exception) { null }
        },
        sessionManager = SessionManager.getInstance(application)
    ),
    private val geminiService: GeminiVisionService = GeminiVisionService()
) : AndroidViewModel(application) {

    val allUsers get() = repository.allUsers
    val users = repository.usersFlow
    val currentUser = repository.currentUser

    fun isPhoneRegistered(phone: String): Boolean {
        val norm = phone.replace(" ", "").replace("-", "")
        if (norm.length < 8) return false
        return repository.allUsers.any { it.phoneNumber.replace(" ", "").replace("-", "") == norm }
    }

    // Filter tontines so each user only sees tontines they created or belong to (Feedback D.1 & C.1)
    val tontines: StateFlow<List<Tontine>> = combine(
        repository.tontines,
        repository.currentUser,
        repository.members
    ) { allTontines, user, membersMap ->
        if (user == null) {
            emptyList()
        } else {
            val normUserPhone = user.phoneNumber.replace(" ", "")
            allTontines.filter { tontine ->
                tontine.creatorId == user.id ||
                membersMap[tontine.id]?.any { m ->
                    m.userId == user.id || m.phoneNumber.replace(" ", "") == normUserPhone
                } == true
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val sessionManager = SessionManager.getInstance(application)

    // Visual styles: Persisted across app restarts (Feedback A.1)
    private val _displayMode = MutableStateFlow(
        sessionManager.getSavedDisplayMode()?.let { saved ->
            try { DisplayMode.valueOf(saved) } catch (e: Exception) { DisplayMode.SYSTEM }
        } ?: DisplayMode.SYSTEM
    )
    val displayMode: StateFlow<DisplayMode> = _displayMode.asStateFlow()

    private val _isDarkMode = MutableStateFlow(
        sessionManager.getSavedDisplayMode() == DisplayMode.DARK.name
    )
    val isDarkMode: StateFlow<Boolean> = _isDarkMode.asStateFlow()

    private val _accentTheme = MutableStateFlow(
        sessionManager.getSavedAccentTheme()?.let { saved ->
            try { AccentTheme.valueOf(saved) } catch (e: Exception) { AccentTheme.EMERALD }
        } ?: AccentTheme.EMERALD
    )
    val accentTheme: StateFlow<AccentTheme> = _accentTheme.asStateFlow()

    fun setDisplayMode(mode: DisplayMode) {
        _displayMode.value = mode
        _isDarkMode.value = mode == DisplayMode.DARK
        sessionManager.setSavedDisplayMode(mode.name)
    }

    fun toggleDarkMode(enabled: Boolean) {
        _isDarkMode.value = enabled
        val mode = if (enabled) DisplayMode.DARK else DisplayMode.LIGHT
        _displayMode.value = mode
        sessionManager.setSavedDisplayMode(mode.name)
    }

    fun setAccentTheme(theme: AccentTheme) {
        _accentTheme.value = theme
        sessionManager.setSavedAccentTheme(theme.name)
    }

    fun createAccount(fullName: String, phoneNumber: String, avatarUrl: String = "") {
        repository.createUser(fullName, phoneNumber, avatarUrl)
    }

    fun registerUser(
        fullName: String,
        phoneNumber: String,
        password: String,
        avatarUrl: String = ""
    ): Result<User> {
        return repository.registerUser(fullName, phoneNumber, password, avatarUrl)
    }

    fun loginUser(phoneNumber: String, password: String): Result<User> {
        return repository.loginUser(phoneNumber, password)
    }

    fun resetPassword(phoneNumber: String, newPassword: String): Result<Unit> {
        return repository.resetPassword(phoneNumber, newPassword)
    }

    fun logout() {
        repository.logout()
    }

    fun deleteAccount() {
        val user = currentUser.value ?: return
        repository.deleteAccount(user.id)
    }

    fun resetAllData() {
        repository.resetAllData()
        _selectedTontineId.value = ""
        _ocrState.value = OcrScanUiState.Idle
    }

    private val _selectedTontineId = MutableStateFlow<String>("")
    val selectedTontineId = _selectedTontineId.asStateFlow()

    private val _ocrState = MutableStateFlow<OcrScanUiState>(OcrScanUiState.Idle)
    val ocrState = _ocrState.asStateFlow()

    companion object {
        val CURRENT_VERSION_STRING: String get() = "v${com.example.BuildConfig.VERSION_NAME}"
    }

    private fun isNewerVersion(serverVer: String, currentVer: String): Boolean {
        return AppUpdateHelper.isNewerVersion(serverVer, currentVer)
    }

    private val _currentAppVersion = MutableStateFlow("v${com.example.BuildConfig.VERSION_NAME}")
    val currentAppVersion: StateFlow<String> = _currentAppVersion.asStateFlow()

    private val _latestServerVersion = MutableStateFlow("v${com.example.BuildConfig.VERSION_NAME}")
    val latestServerVersion: StateFlow<String> = _latestServerVersion.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _isUpdateAvailable = MutableStateFlow(false)
    val isUpdateAvailable: StateFlow<Boolean> = _isUpdateAvailable.asStateFlow()

    private val _isDownloadingUpdate = MutableStateFlow(false)
    val isDownloadingUpdate: StateFlow<Boolean> = _isDownloadingUpdate.asStateFlow()

    private val _updateProgress = MutableStateFlow(0f)
    val updateProgress: StateFlow<Float> = _updateProgress.asStateFlow()

    private val _isUpdateReadyToRestart = MutableStateFlow(false)
    val isUpdateReadyToRestart: StateFlow<Boolean> = _isUpdateReadyToRestart.asStateFlow()

    private val _updateStatusMessage = MutableStateFlow<String?>(null)
    val updateStatusMessage: StateFlow<String?> = _updateStatusMessage.asStateFlow()

    private var downloadedApkFile: File? = null

    val serverDownloadUrl: StateFlow<String> = repository.serverDownloadUrl
    val serverReleasePageUrl: StateFlow<String> = repository.serverReleasePageUrl
    val serverReleaseNotes: StateFlow<String> = repository.serverReleaseNotes

    private val _showDownloadConfigModal = MutableStateFlow(false)
    val showDownloadConfigModal: StateFlow<Boolean> = _showDownloadConfigModal.asStateFlow()

    fun openDownloadConfigModal() {
        _showDownloadConfigModal.value = true
    }

    fun dismissDownloadConfigModal() {
        _showDownloadConfigModal.value = false
    }

    fun setServerDownloadUrl(url: String) {
        repository.updateServerDownloadUrl(url)
        _showDownloadConfigModal.value = false
    }

    init {
        // Wire realtime push notification delivery to Android NotificationManager
        repository.onNotificationArrived = { notif ->
            val sessionManager = SessionManager.getInstance(application)
            if (!sessionManager.isNotificationDispatched(notif.id)) {
                sessionManager.markNotificationDispatched(notif.id)
                NotificationHelper.showSystemNotification(
                    context = application,
                    notificationId = notif.id.hashCode(),
                    title = notif.title,
                    message = notif.message,
                    tontineId = notif.tontineId,
                    notificationDocId = notif.id
                )
            }
        }

        // Default to first tontine
        viewModelScope.launch {
            repository.tontines.collect { list ->
                if (_selectedTontineId.value.isEmpty() && list.isNotEmpty()) {
                    _selectedTontineId.value = list.first().id
                }
            }
        }

        // Schedule periodic background push notification synchronization
        TontineNotificationSyncJob.schedule(application)

        // Evaluate scheduled tontine reminders (mid-month, J-7, J-1, unpaid in interval)
        viewModelScope.launch {
            combine(
                tontines,
                repository.cycles,
                repository.transactions,
                currentUser
            ) { tList, _, _, user ->
                user != null && tList.isNotEmpty()
            }.collect { ready ->
                if (ready) {
                    repository.evaluateScheduledRemindersForCurrentUser(sessionManager)
                }
            }
        }

        // Realtime server version check across all devices
        viewModelScope.launch {
            repository.serverAppVersion.collect { serverVer ->
                _latestServerVersion.value = serverVer
                val current = "v${com.example.BuildConfig.VERSION_NAME}"
                _currentAppVersion.value = current
                sessionManager.setAppliedVersion(current)
                val hasNew = isNewerVersion(serverVer, current)
                _isUpdateAvailable.value = hasNew
                if (hasNew) {
                    val notifKey = "update_notif_$serverVer"
                    if (!sessionManager.isNotificationDispatched(notifKey)) {
                        sessionManager.markNotificationDispatched(notifKey)
                        NotificationHelper.showSystemNotification(
                            context = getApplication<android.app.Application>(),
                            notificationId = 99991,
                            title = "🚀 Mise à jour $serverVer disponible",
                            message = "TontinePay $serverVer est disponible avec de nouvelles fonctionnalités d'administration et rappels automatiques !",
                            tontineId = null,
                            notificationDocId = notifKey
                        )
                    }
                }
            }
        }
    }

    val selectedTontine: StateFlow<Tontine?> = combine(
        repository.tontines,
        _selectedTontineId
    ) { list, id ->
        list.find { it.id == id } ?: list.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val currentMembers: StateFlow<List<TontineMember>> = combine(
        repository.members,
        _selectedTontineId
    ) { map, id ->
        map[id] ?: emptyList()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Dynamic cycle calculation with accurate pot collected from validated transactions
    val currentCycle: StateFlow<TontineCycle?> = combine(
        repository.cycles,
        repository.transactions,
        _selectedTontineId
    ) { map, txns, id ->
        val cycle = map[id]?.find { it.status == CycleStatus.ACTIVE } ?: map[id]?.lastOrNull()
        if (cycle != null) {
            val validatedSum = txns.filter { it.cycleId == cycle.id && it.status == TransactionStatus.VALIDATED }
                .sumOf { it.amount }
            cycle.copy(potCollected = maxOf(cycle.potCollected, validatedSum))
        } else null
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    fun refreshData() {
        viewModelScope.launch {
            _isRefreshing.value = true
            repository.evaluateScheduledRemindersForCurrentUser(sessionManager)
            delay(600)
            _isRefreshing.value = false
        }
    }

    val currentTransactions: StateFlow<List<Transaction>> = combine(
        repository.transactions,
        currentCycle
    ) { list, cycle ->
        if (cycle == null) emptyList()
        else list.filter { it.cycleId == cycle.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Pending validations count where current user is receiver
    val pendingValidationsForCurrentUser: StateFlow<List<Transaction>> = combine(
        repository.transactions,
        currentUser
    ) { txns, user ->
        if (user == null) emptyList()
        else txns.filter { it.receiverId == user.id && it.status == TransactionStatus.PENDING_VALIDATION }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Group activity items for selected tontine
    val currentActivities: StateFlow<List<ActivityItem>> = combine(
        repository.activities,
        _selectedTontineId
    ) { acts, id ->
        acts.filter { it.tontineId == id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Notifications for current user (excluding update announcements for versions already installed)
    val userNotifications: StateFlow<List<AppNotification>> = combine(
        repository.notifications,
        currentUser,
        _currentAppVersion
    ) { notifs, user, installedVer ->
        if (user == null) emptyList()
        else notifs.filter { notif ->
            (notif.userId == user.id || notif.userId == "ALL" || notif.userId.isEmpty()) &&
                AppUpdateHelper.isUpdateNotificationRelevant(notif.id, installedVer)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val unreadNotificationsCount: StateFlow<Int> = userNotifications.map { list ->
        list.count { !it.isRead }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    // Cotisation Matrix (Vert = Validé, Jaune = En attente, Rouge = Non payé/Retard, Or = Bénéficiaire en exergue)
    val cotisationMatrix: StateFlow<List<MemberCotisationStatus>> = combine(
        currentMembers,
        currentTransactions,
        currentCycle,
        selectedTontine
    ) { members, txns, cycle, tontine ->
        val isExempt = tontine?.isBeneficiaryExempt ?: true
        val contributionAmount = tontine?.contributionAmount ?: 0.0
        val penalty = tontine?.latePenaltyFee ?: 0.0

        val activeSorted = members.filter { !it.isPendingApproval }.sortedBy { it.payoutOrder }
        val currentBeneficiaryMemberId = activeSorted.firstOrNull { member ->
            if (cycle?.beneficiaryMemberId?.isNotBlank() == true) {
                member.id == cycle.beneficiaryMemberId
            } else {
                member.id == cycle?.beneficiaryId ||
                    (member.userId == cycle?.beneficiaryId && members.count { it.userId == member.userId } == 1)
            }
        }?.id

        val currentOrder = activeSorted.find { it.id == currentBeneficiaryMemberId }?.payoutOrder
            ?: cycle?.cycleNumber
            ?: 1
        val nextBeneficiaryMemberId = activeSorted.firstOrNull { it.payoutOrder > currentOrder }?.id
            ?: if (activeSorted.size > 1) {
                if (tontine?.autoRotation == true) {
                    activeSorted.getOrNull(1)?.id ?: activeSorted.firstOrNull()?.id
                } else {
                    activeSorted.firstOrNull()?.id
                }
            } else null

        val dueStr = if (tontine != null) com.example.data.TontineDateHelper.resolveTurnDateString(tontine, cycle) else ""
        val nowMillis = System.currentTimeMillis()
        val dueCal = if (dueStr.isNotBlank()) com.example.data.TontineDateHelper.parseTontineDate(dueStr, nowMillis) else null
        val isPastDue = tontine != null && !tontine.isEffectivelyPending && dueCal != null &&
            !com.example.data.TontineDateHelper.isWithinContributionInterval(nowMillis, tontine.startDate, dueStr) &&
            com.example.data.TontineDateHelper.daysBetweenCalendarDays(nowMillis, dueCal.timeInMillis) < 0

        members.map { member ->
            val isBeneficiarySlot = if (currentBeneficiaryMemberId != null) {
                member.id == currentBeneficiaryMemberId
            } else {
                member.id == cycle?.beneficiaryId || (member.userId == cycle?.beneficiaryId && members.count { it.userId == member.userId } == 1)
            }
            val isNextSlot = nextBeneficiaryMemberId != null && member.id == nextBeneficiaryMemberId && member.id != currentBeneficiaryMemberId

            if (isExempt && isBeneficiarySlot) {
                MemberCotisationStatus(
                    member = member,
                    status = CotisationStatus.BENEFICIARY_EXEMPT,
                    amountDue = 0.0,
                    penaltyFee = 0.0,
                    isCurrentBeneficiary = true,
                    isNextBeneficiary = false
                )
            } else {
                val memberTxn = txns.firstOrNull { txn ->
                    if (txn.senderMemberId.isNotBlank()) {
                        txn.senderMemberId == member.id
                    } else {
                        txn.senderId == member.userId && members.count { it.userId == member.userId } == 1
                    }
                }
                when (memberTxn?.status) {
                    TransactionStatus.VALIDATED -> MemberCotisationStatus(
                        member = member,
                        status = CotisationStatus.VALIDATED,
                        transaction = memberTxn,
                        amountDue = 0.0,
                        penaltyFee = 0.0,
                        isCurrentBeneficiary = isBeneficiarySlot,
                        isNextBeneficiary = isNextSlot
                    )
                    TransactionStatus.PENDING_VALIDATION, TransactionStatus.PENDING_AI -> MemberCotisationStatus(
                        member = member,
                        status = CotisationStatus.PENDING,
                        transaction = memberTxn,
                        amountDue = 0.0,
                        penaltyFee = 0.0,
                        isCurrentBeneficiary = isBeneficiarySlot,
                        isNextBeneficiary = isNextSlot
                    )
                    else -> {
                        if (isPastDue && penalty > 0.0) {
                            MemberCotisationStatus(
                                member = member,
                                status = CotisationStatus.LATE_UNPAID,
                                amountDue = contributionAmount + penalty,
                                penaltyFee = penalty,
                                isCurrentBeneficiary = isBeneficiarySlot,
                                isNextBeneficiary = isNextSlot
                            )
                        } else {
                            MemberCotisationStatus(
                                member = member,
                                status = CotisationStatus.UNPAID,
                                amountDue = contributionAmount,
                                penaltyFee = 0.0,
                                isCurrentBeneficiary = isBeneficiarySlot,
                                isNextBeneficiary = isNextSlot
                            )
                        }
                    }
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun selectTontine(id: String) {
        _selectedTontineId.value = id
    }

    fun switchUser(userId: String) {
        repository.switchUser(userId)
    }

    fun updateUserProfile(
        fullName: String,
        phoneNumber: String = "",
        avatarUrl: String,
        prefs: NotificationPreferences
    ) {
        val user = currentUser.value ?: return
        val effectivePhone = if (phoneNumber.isNotBlank()) phoneNumber else user.phoneNumber
        repository.updateUserProfile(user.id, fullName, effectivePhone, avatarUrl, prefs)
    }

    fun updateUserProfile(fullName: String, avatarUrl: String, prefs: NotificationPreferences) {
        val user = currentUser.value ?: return
        repository.updateUserProfile(user.id, fullName, user.phoneNumber, avatarUrl, prefs)
    }

    fun deleteProfilePhoto() {
        val user = currentUser.value ?: return
        repository.updateUserProfile(user.id, user.fullName, user.phoneNumber, "", user.preferences)
    }

    fun markNotificationAsRead(id: String) {
        repository.markNotificationAsRead(id)
    }

    fun markAllNotificationsAsRead() {
        val user = currentUser.value ?: return
        repository.markAllNotificationsAsRead(user.id)
    }

    fun simulateNotification(type: NotificationType) {
        val user = currentUser.value ?: return
        val (title, msg) = when (type) {
            NotificationType.DEADLINE -> "Rappel Échéance" to "La date limite de cotisation pour le tour actif arrive à échéance dans 48h !"
            NotificationType.PAYOUT_TURN -> "C'est votre tour d'encaisser !" to "Félicitations, vous recevrez la cagnotte ce tour-ci !"
            NotificationType.VALIDATION -> "Paiement Validé" to "Votre reçu Mobile Money a été validé."
            NotificationType.INVITATION -> "Nouvelle Tontine" to "Vous avez été invité(e) dans une nouvelle tontine."
            NotificationType.SYSTEM -> "Information TontinePay" to "L'ordre de passage officiel a été mis à jour par l'administrateur."
        }
        repository.triggerNotification(user.id, type, title, msg, _selectedTontineId.value)
    }

    fun inviteUserByPhone(
        phoneNumber: String,
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val tId = _selectedTontineId.value
        if (tId.isEmpty()) {
            onError("Aucune tontine sélectionnée")
            return
        }
        val result = repository.inviteUserByPhone(tId, phoneNumber)
        result.onSuccess(onSuccess).onFailure { onError(it.message ?: "Erreur d'invitation") }
    }

    fun joinTontineByCode(
        code: String,
        onSuccess: (Tontine) -> Unit,
        onError: (String) -> Unit
    ) {
        val user = currentUser.value
        if (user == null) {
            onError("Veuillez d'abord créer votre profil utilisateur")
            return
        }
        val result = repository.joinTontineByInviteCode(code, user)
        result.onSuccess {
            _selectedTontineId.value = it.id
            onSuccess(it)
        }.onFailure {
            onError(it.message ?: "Code d'invitation introuvable")
        }
    }

    fun leaveTontine(
        tontineId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val user = currentUser.value ?: run {
            onError("Utilisateur non connecté")
            return
        }
        val result = repository.leaveTontine(tontineId, user.id)
        result.onSuccess {
            if (_selectedTontineId.value == tontineId) {
                _selectedTontineId.value = ""
            }
            onSuccess()
        }.onFailure {
            onError(it.message ?: "Impossible de quitter la tontine")
        }
    }

    fun resetOcrState() {
        _ocrState.value = OcrScanUiState.Idle
    }

    fun isDuplicateTransactionId(transactionId: String): Boolean =
        repository.isDuplicateTransactionId(transactionId)

    // OCR Analysis with Hybrid ML Kit + Gemini Vision
    fun analyzeReceipt(bitmap: Bitmap, hintProvider: String? = null) {
        viewModelScope.launch {
            _ocrState.value = OcrScanUiState.Scanning("Analyse OCR et extraction des critères de paiement...")
            delay(300)

            val result = geminiService.analyzeReceipt(bitmap, hintProvider)
            result.onSuccess { data ->
                _ocrState.value = OcrScanUiState.Success(data)
            }.onFailure { err ->
                _ocrState.value = OcrScanUiState.GeneralError(err.message ?: "Échec de lecture du reçu")
            }
        }
    }

    fun submitTransaction(
        extractedData: ExtractedReceiptData,
        senderMemberId: String? = null,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val cycle = currentCycle.value ?: run {
            onError("Aucun cycle actif trouvé")
            return
        }
        val user = currentUser.value ?: run {
            onError("Veuillez d'abord créer votre profil utilisateur")
            return
        }

        val currentTontineId = _selectedTontineId.value
        val allMembersInTontine = repository.members.value[currentTontineId] ?: emptyList()
        val userSlots = allMembersInTontine.filter { it.userId == user.id && !it.isPendingApproval }
        val effectiveSlotId = senderMemberId ?: _activeSlotMemberId.value ?: userSlots.firstOrNull()?.id ?: ""
        val effectiveSlot = userSlots.find { it.id == effectiveSlotId }
        val effectiveSenderName = if (effectiveSlot != null) effectiveSlot.getPartDisplayName(allMembersInTontine) else user.fullName

        val result = repository.submitTransaction(
            cycleId = cycle.id,
            sender = user,
            receiverId = cycle.beneficiaryId,
            receiverName = cycle.beneficiaryName,
            receiverPhone = cycle.beneficiaryPhone,
            amount = extractedData.amount,
            currency = extractedData.currency,
            extractedData = extractedData,
            senderMemberId = effectiveSlotId,
            receiverMemberId = cycle.beneficiaryMemberId,
            senderDisplayName = effectiveSenderName
        )

        result.onSuccess {
            _ocrState.value = OcrScanUiState.Idle
            onSuccess()
        }.onFailure {
            onError(it.message ?: "Erreur de soumission")
        }
    }

    fun validatePayment(txnId: String) {
        repository.validateTransaction(txnId)
    }

    fun rejectPayment(txnId: String, reason: String) {
        repository.rejectTransaction(txnId, reason)
    }

    fun createTontine(
        name: String,
        description: String,
        amount: Double,
        frequency: TontineFrequency,
        currency: String,
        memberCount: Int,
        startDate: String = "01 du mois",
        endDate: String = "25 du mois",
        latePenaltyFee: Double = 0.0,
        isBeneficiaryExempt: Boolean = true,
        isPendingLaunch: Boolean = false,
        autoRotation: Boolean = false
    ) {
        val newTontine = repository.createTontine(
            name, description, amount, frequency, currency, memberCount, startDate, endDate, latePenaltyFee, isBeneficiaryExempt, isPendingLaunch, autoRotation
        )
        _selectedTontineId.value = newTontine.id
    }

    fun updateTontineSettings(
        name: String,
        description: String,
        amount: Double,
        frequency: TontineFrequency,
        currency: String,
        startDate: String,
        endDate: String,
        latePenaltyFee: Double,
        isBeneficiaryExempt: Boolean = true,
        autoRotation: Boolean = false,
        isPendingLaunch: Boolean = false
    ) {
        val tId = _selectedTontineId.value
        if (tId.isNotEmpty()) {
            repository.updateTontineSettings(
                tId, name, description, amount, frequency, currency, startDate, endDate, latePenaltyFee, isBeneficiaryExempt, autoRotation, isPendingLaunch
            )
        }
    }

    // Active Profile Slot in current Tontine (Feedback E)
    private val _activeSlotMemberId = MutableStateFlow<String?>(null)
    val activeSlotMemberId: StateFlow<String?> = _activeSlotMemberId.asStateFlow()

    fun setActiveSlot(memberId: String) {
        _activeSlotMemberId.value = memberId
    }

    private data class GitHubReleaseInfo(
        val tag: String,
        val apkUrl: String,
        val htmlUrl: String,
        val notes: String
    )

    private fun buildUpdateHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun fetchLatestGitHubRelease(client: OkHttpClient): GitHubReleaseInfo? {
        fun parseReleaseJson(json: JSONObject): GitHubReleaseInfo? {
            if (json.optBoolean("draft", false)) return null
            val gitTag = json.optString("tag_name").trim()
            if (gitTag.isBlank()) return null
            val normTag = AppUpdateHelper.normalizeTag(gitTag)
            val htmlUrl = json.optString("html_url").trim().ifBlank {
                "https://github.com/Rowskil/TontinePay/releases/tag/$normTag"
            }
            val notes = json.optString("body").trim()
            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url").trim()
                        break
                    }
                }
            }
            if (apkUrl.isBlank()) {
                apkUrl = "https://github.com/Rowskil/TontinePay/releases/download/$normTag/TontinePay-$normTag.apk"
            }
            return GitHubReleaseInfo(tag = normTag, apkUrl = apkUrl, htmlUrl = htmlUrl, notes = notes)
        }

        // 1. Try /releases/latest first
        try {
            val req = Request.Builder()
                .url("https://api.github.com/repos/Rowskil/TontinePay/releases/latest")
                .header("Accept", "application/vnd.github.v3+json")
                .header("User-Agent", "TontinePay-Android")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bodyStr = resp.body?.string()
                    if (!bodyStr.isNullOrBlank()) {
                        parseReleaseJson(JSONObject(bodyStr))?.let { return it }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("TontineViewModel", "GitHub /releases/latest check failed: ${e.message}")
        }

        // 2. Fallback to /releases?per_page=5
        try {
            val req = Request.Builder()
                .url("https://api.github.com/repos/Rowskil/TontinePay/releases?per_page=5")
                .header("Accept", "application/vnd.github.v3+json")
                .header("User-Agent", "TontinePay-Android")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bodyStr = resp.body?.string()
                    if (!bodyStr.isNullOrBlank()) {
                        val arr = JSONArray(bodyStr)
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            parseReleaseJson(obj)?.let { return it }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("TontineViewModel", "GitHub /releases list check failed: ${e.message}")
        }
        return null
    }

    private fun isUrlReachable(client: OkHttpClient, url: String): Boolean {
        if (url.isBlank()) return false
        return try {
            val req = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", "TontinePay-Android")
                .build()
            client.newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        } catch (_: Exception) {
            false
        }
    }

    fun checkForServerUpdate(onComplete: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch {
            _isCheckingUpdate.value = true
            _updateStatusMessage.value = null
            val current = "v${com.example.BuildConfig.VERSION_NAME}"
            _currentAppVersion.value = current
            var serverVer = current
            var downloadUrl = repository.serverDownloadUrl.value
            var releaseNotes = repository.serverReleaseNotes.value
            var releasePageUrl = repository.serverReleasePageUrl.value

            // 1. Check cached or latest version in Firestore
            var firestoreReachable = false
            try {
                val doc = repository.firestore?.collection("system")?.document("app_update")?.get()?.await()
                if (doc != null && doc.exists()) {
                    firestoreReachable = true
                    doc.getString("latestVersion")?.trim()?.takeIf { it.isNotBlank() }?.let {
                        serverVer = AppUpdateHelper.normalizeTag(it)
                    }
                    doc.getString("downloadUrl")?.trim()?.takeIf { it.isNotBlank() }?.let {
                        downloadUrl = it
                    }
                    doc.getString("releaseNotes")?.trim()?.takeIf { it.isNotBlank() }?.let {
                        releaseNotes = it
                    }
                    doc.getString("releasePageUrl")?.trim()?.takeIf { it.isNotBlank() }?.let {
                        releasePageUrl = it
                    }
                }
            } catch (e: Exception) {
                Log.w("TontineViewModel", "Could not fetch app_update from Firestore: ${e.message}")
            }

            // 2. Direct upstream check on GitHub Releases API
            var githubInfo: GitHubReleaseInfo? = null
            var firestoreUrlReachable = true
            withContext(Dispatchers.IO) {
                val client = buildUpdateHttpClient()
                githubInfo = fetchLatestGitHubRelease(client)
                val info = githubInfo
                if (info != null) {
                    val comparisonWithServer = AppUpdateHelper.compareVersions(info.tag, serverVer)
                    when {
                        comparisonWithServer > 0 -> {
                            // GitHub has a newer published release than Firestore
                            serverVer = info.tag
                            downloadUrl = info.apkUrl
                            releasePageUrl = info.htmlUrl
                            if (info.notes.isNotBlank()) releaseNotes = info.notes
                            repository.syncServerUpdate(serverVer, downloadUrl, releaseNotes, releasePageUrl)
                        }
                        comparisonWithServer == 0 -> {
                            // Same version: ensure the download URL matches the live GitHub asset
                            if (info.apkUrl.isNotBlank() && info.apkUrl != downloadUrl) {
                                downloadUrl = info.apkUrl
                                releasePageUrl = info.htmlUrl
                                repository.syncServerUpdate(serverVer, downloadUrl, releaseNotes, releasePageUrl)
                            } else {
                                releasePageUrl = info.htmlUrl
                            }
                        }
                        else -> {
                            // Firestore reports a version newer than GitHub's latest release.
                            // Verify its APK URL actually exists; if 404, don't advertise an unpublished APK!
                            firestoreUrlReachable = isUrlReachable(client, downloadUrl)
                            if (!firestoreUrlReachable) {
                                Log.w("TontineViewModel", "Firestore version $serverVer APK returned non-2xx; using published GitHub release ${info.tag}")
                                serverVer = info.tag
                                downloadUrl = info.apkUrl
                                releasePageUrl = info.htmlUrl
                                if (info.notes.isNotBlank()) releaseNotes = info.notes
                                repository.syncServerUpdate(serverVer, downloadUrl, releaseNotes, releasePageUrl)
                            }
                        }
                    }
                } else if (isNewerVersion(serverVer, current) && downloadUrl.isNotBlank()) {
                    firestoreUrlReachable = isUrlReachable(client, downloadUrl)
                }
            }

            if (!firestoreReachable && githubInfo == null) {
                _updateStatusMessage.value = "Impossible de joindre GitHub ou Firestore. Vérifiez votre connexion."
            }

            _latestServerVersion.value = serverVer
            val hasNew = isNewerVersion(serverVer, current)
            _isUpdateAvailable.value = hasNew
            if (hasNew && downloadUrl.isNotBlank()) {
                repository.syncServerUpdate(serverVer, downloadUrl, releaseNotes, releasePageUrl)
            }
            _isCheckingUpdate.value = false
            onComplete?.invoke(hasNew)
        }
    }

    fun dismissUpdateBanner() {
        _isUpdateAvailable.value = false
    }

    private fun resolveApkOutputFile(context: Context, versionTag: String): File {
        val safeVer = AppUpdateHelper.normalizeTag(versionTag).ifBlank { "latest" }
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val extDownloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        val baseDir = if (extDownloads != null) {
            extDownloads
        } else {
            File(context.filesDir, "updates")
        }
        if (!baseDir.exists()) baseDir.mkdirs()
        return File(baseDir, "TontinePay-$safeVer.apk")
    }

    fun downloadAndApplyUpdate(context: Context? = null, onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            if (context == null) {
                onComplete()
                return@launch
            }
            if (_isDownloadingUpdate.value) {
                Toast.makeText(context, "Téléchargement déjà en cours...", Toast.LENGTH_SHORT).show()
                onComplete()
                return@launch
            }

            _updateStatusMessage.value = null
            _isUpdateReadyToRestart.value = false
            _isDownloadingUpdate.value = true
            _updateProgress.value = 0f

            var targetVer = _latestServerVersion.value
            var rawUrl = repository.serverDownloadUrl.value.trim()
            var fallbackPageUrl = repository.serverReleasePageUrl.value.trim()
                .ifBlank { "https://github.com/Rowskil/TontinePay/releases" }

            val downloadResult: Result<File> = withContext(Dispatchers.IO) {
                try {
                    val client = buildUpdateHttpClient()
                    // Resolve live GitHub asset if current URL is blank, placeholder, or unreachable
                    if (rawUrl.isBlank() || rawUrl.contains("europe-west2.run.app") || !rawUrl.endsWith(".apk", ignoreCase = true) || !isUrlReachable(client, rawUrl)) {
                        val gh = fetchLatestGitHubRelease(client)
                        if (gh != null) {
                            targetVer = gh.tag
                            rawUrl = gh.apkUrl
                            fallbackPageUrl = gh.htmlUrl
                            repository.syncServerUpdate(gh.tag, gh.apkUrl, gh.notes, gh.htmlUrl)
                        }
                    }

                    if (rawUrl.isBlank()) {
                        return@withContext Result.failure(IllegalStateException("Lien APK indisponible sur GitHub Releases."))
                    }

                    val req = Request.Builder()
                        .url(rawUrl)
                        .header("User-Agent", "TontinePay-Android")
                        .build()

                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            return@withContext Result.failure(
                                IllegalStateException("Fichier APK introuvable sur le serveur (HTTP ${resp.code}).")
                            )
                        }
                        val body = resp.body
                            ?: return@withContext Result.failure(IllegalStateException("Réponse vide du serveur."))

                        val destFile = resolveApkOutputFile(context, targetVer)
                        val partFile = File(destFile.parentFile, "${destFile.name}.part")
                        if (partFile.exists()) partFile.delete()
                        if (destFile.exists()) destFile.delete()

                        val totalBytes = body.contentLength()
                        var downloadedBytes = 0L
                        val buffer = ByteArray(16 * 1024)

                        body.byteStream().use { input ->
                            FileOutputStream(partFile).use { output ->
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    downloadedBytes += read
                                    if (totalBytes > 0L) {
                                        _updateProgress.value = (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                                    } else {
                                        // Unknown content-length: smooth asymptotic progress
                                        val approx = 1f - 1f / (1f + downloadedBytes / 2_000_000f)
                                        _updateProgress.value = approx.coerceIn(0.05f, 0.95f)
                                    }
                                }
                                output.flush()
                            }
                        }

                        // Verify ZIP/APK magic header ('P','K') and minimum reasonable size
                        val header = ByteArray(2)
                        val validMagic = partFile.length() > 50_000L && partFile.inputStream().use { it.read(header) == 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() }
                        if (!validMagic) {
                            partFile.delete()
                            return@withContext Result.failure(
                                IllegalStateException("Le fichier téléchargé n'est pas un APK valide.")
                            )
                        }

                        if (!partFile.renameTo(destFile)) {
                            partFile.copyTo(destFile, overwrite = true)
                            partFile.delete()
                        }
                        _updateProgress.value = 1f
                        Result.success(destFile)
                    }
                } catch (e: Exception) {
                    Log.e("TontineViewModel", "APK download error", e)
                    Result.failure(e)
                }
            }

            _latestServerVersion.value = targetVer
            _isDownloadingUpdate.value = false

            downloadResult.onSuccess { apkFile ->
                downloadedApkFile = apkFile
                _isUpdateReadyToRestart.value = true
                _updateStatusMessage.value = "APK téléchargé (${apkFile.name}). Prêt à installer."
                Toast.makeText(context, "Téléchargement terminé ! Lancement de l'installation...", Toast.LENGTH_SHORT).show()
                installDownloadedApk(context)
            }.onFailure { err ->
                _updateProgress.value = 0f
                _isUpdateReadyToRestart.value = false
                val msg = err.message ?: "Échec du téléchargement in-app."
                _updateStatusMessage.value = "$msg Utilisez le téléchargement via navigateur ci-dessous."
                Toast.makeText(context, "$msg Ouverture via navigateur...", Toast.LENGTH_LONG).show()
                openBrowserUrl(context, fallbackPageUrl)
            }
            onComplete()
        }
    }

    fun openExternalDownload(context: Context) {
        viewModelScope.launch {
            _updateStatusMessage.value = null
            var targetUrl = repository.serverDownloadUrl.value.trim()
            val pageFallback = repository.serverReleasePageUrl.value.trim()
                .ifBlank { "https://github.com/Rowskil/TontinePay/releases" }

            val resolvedUrl = withContext(Dispatchers.IO) {
                val client = buildUpdateHttpClient()
                if (targetUrl.isNotBlank() && isUrlReachable(client, targetUrl)) {
                    targetUrl
                } else {
                    val gh = fetchLatestGitHubRelease(client)
                    if (gh != null) {
                        _latestServerVersion.value = gh.tag
                        repository.syncServerUpdate(gh.tag, gh.apkUrl, gh.notes, gh.htmlUrl)
                        if (isUrlReachable(client, gh.apkUrl)) gh.apkUrl else gh.htmlUrl
                    } else {
                        pageFallback
                    }
                }
            }

            openBrowserUrl(context, resolvedUrl)
        }
    }

    fun installDownloadedApk(context: Context) {
        val apkFile = downloadedApkFile
            ?: resolveApkOutputFile(context, _latestServerVersion.value).takeIf { it.exists() }
        if (apkFile == null || !apkFile.exists()) {
            _isUpdateReadyToRestart.value = false
            downloadAndApplyUpdate(context)
            return
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                _updateStatusMessage.value = "Autorisez l'installation d'apps inconnues pour TontinePay, puis appuyez sur « Installer l'APK »."
                Toast.makeText(
                    context,
                    "Autorisez l'installation depuis cette source pour TontinePay, puis revenez appuyer sur Installer.",
                    Toast.LENGTH_LONG
                ).show()
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(settingsIntent)
                return
            }

            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
        } catch (e: Exception) {
            Log.e("TontineViewModel", "Failed to launch APK installer", e)
            Toast.makeText(context, "Impossible de lancer l'installeur Android. Ouverture dans le navigateur...", Toast.LENGTH_LONG).show()
            openExternalDownload(context)
        }
    }

    private fun openBrowserUrl(context: Context, url: String) {
        val cleanUrl = url.trim().ifBlank { "https://github.com/Rowskil/TontinePay/releases" }
        try {
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(browserIntent)
        } catch (e: Exception) {
            Log.w("TontineViewModel", "Direct browser VIEW failed, trying chooser: ${e.message}")
            try {
                val fallbackIntent = Intent.createChooser(
                    Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)),
                    "Télécharger TontinePay"
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            } catch (e2: Exception) {
                Log.e("TontineViewModel", "Could not open URL: ${e2.message}")
                Toast.makeText(context, "Aucun navigateur disponible pour ouvrir $cleanUrl", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun restartAppAfterUpdate(context: Context? = null) {
        if (context != null && downloadedApkFile?.exists() == true) {
            installDownloadedApk(context)
            return
        }
        _isUpdateReadyToRestart.value = false
        _isUpdateAvailable.value = false
        _currentAppVersion.value = sessionManager.getAppliedVersion()
        refreshData()
        if (context != null) {
            try {
                val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    context.startActivity(intent)
                    if (context is Activity) {
                        context.finish()
                    }
                    Runtime.getRuntime().exit(0)
                }
            } catch (e: Exception) {
                Log.e("TontineViewModel", "Restart fallback", e)
            }
        }
    }

    fun launchTontine(tontineId: String) {
        repository.launchTontine(tontineId)
    }

    fun triggerNextTurn(
        tontineId: String,
        startDate: String? = null,
        endDate: String? = null,
        targetMemberId: String? = null,
        onSuccess: (TontineCycle) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val result = repository.triggerNextTurn(tontineId, startDate, endDate, targetMemberId)
        result.onSuccess(onSuccess).onFailure { onError(it.message ?: "Impossible de déclencher le tour") }
    }

    fun updateContributionPeriod(tontineId: String, startDate: String, endDate: String) {
        repository.updateContributionPeriod(tontineId, startDate, endDate)
    }

    fun sendTargetedUnpaidReminders(tontineId: String): Int {
        return repository.sendTargetedUnpaidReminders(tontineId)
    }

    fun deleteCurrentTontine() {
        val tId = _selectedTontineId.value
        if (tId.isNotEmpty()) {
            repository.deleteTontine(tId)
            val remaining = repository.tontines.value
            _selectedTontineId.value = remaining.firstOrNull()?.id ?: ""
        }
    }

    fun removeMember(memberId: String) {
        val tId = _selectedTontineId.value
        if (tId.isNotEmpty()) {
            repository.removeMember(tId, memberId)
            if (_activeSlotMemberId.value == memberId) {
                val remaining = repository.members.value[tId]?.filter { it.userId == currentUser.value?.id && it.id != memberId }
                _activeSlotMemberId.value = remaining?.firstOrNull()?.id
            }
        }
    }

    fun reorderMember(memberId: String, newOrder: Int) {
        val tId = _selectedTontineId.value
        if (!tId.isNullOrEmpty()) {
            repository.reorderMember(tId, memberId, newOrder)
        }
    }

    fun reorderAllMembers(orderedMemberIds: List<String>) {
        val tId = _selectedTontineId.value
        if (!tId.isNullOrEmpty()) {
            repository.reorderAllMembers(tId, orderedMemberIds)
        }
    }

    fun addMember(fullName: String, phone: String) {
        val tontineId = _selectedTontineId.value
        val userId = currentUser.value?.id
        if (tontineId.isNotEmpty()) {
            repository.addMember(tontineId, fullName, phone, requestedByUserId = userId)
        }
    }

    fun setCoAdmin(tontineId: String, memberId: String?) {
        repository.setCoAdmin(tontineId, memberId)
    }

    fun approvePendingMember(tontineId: String, memberId: String) {
        repository.approvePendingMember(tontineId, memberId)
    }

    fun rejectPendingMember(tontineId: String, memberId: String) {
        repository.rejectPendingMember(tontineId, memberId)
    }

    fun addAdditionalProfileSlot(
        aliasLabel: String,
        onSuccess: (TontineMember) -> Unit,
        onError: (String) -> Unit
    ) {
        val tId = _selectedTontineId.value
        val user = currentUser.value
        if (tId.isEmpty() || user == null) {
            onError("Opération impossible")
            return
        }
        val result = repository.addAdditionalProfileSlot(tId, user.id, aliasLabel)
        result.onSuccess {
            _activeSlotMemberId.value = it.id
            onSuccess(it)
        }.onFailure {
            onError(it.message ?: "Erreur lors de l'ajout de la part")
        }
    }

    fun testNotificationSystem() {
        val user = currentUser.value
        val title = "🔔 Test Notifications TontinePay"
        val message = "Le système d'alertes en temps réel et notifications push fonctionne parfaitement !"
        val notifId = (System.currentTimeMillis() % 100000).toInt()
        NotificationHelper.showSystemNotification(
            context = getApplication<android.app.Application>(),
            notificationId = notifId,
            title = title,
            message = message,
            tontineId = _selectedTontineId.value.ifBlank { null }
        )
        if (user != null) {
            repository.triggerNotification(
                userId = user.id,
                type = NotificationType.SYSTEM,
                title = title,
                message = message,
                tontineId = _selectedTontineId.value.ifBlank { null }
            )
        }
    }
}
