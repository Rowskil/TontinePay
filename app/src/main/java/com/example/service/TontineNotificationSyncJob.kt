package com.example.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.AppUpdateHelper
import com.example.data.SessionManager
import com.example.model.*
import com.example.ui.NotificationHelper
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await

class TontineNotificationSyncJob : JobService() {

    private val jobScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var activeJob: Job? = null
    @Volatile
    private var isStopped = false

    override fun onStartJob(params: JobParameters?): Boolean {
        isStopped = false
        activeJob?.cancel()
        activeJob = jobScope.launch {
            try {
                val context = applicationContext
                val sessionManager = SessionManager.getInstance(context)
                val activeUserId = sessionManager.getActiveUserId()

                if (activeUserId != null) {
                    try {
                        FirebaseApp.initializeApp(context)
                    } catch (_: Exception) {
                    }

                    val firestore = try {
                        val dbId = context.getString(R.string.firestore_database_id)
                        FirebaseFirestore.getInstance(FirebaseApp.getInstance(), dbId)
                    } catch (e: Exception) {
                        try { FirebaseFirestore.getInstance() } catch (_: Exception) { null }
                    }

                    if (firestore != null) {
                        // 1. Sync pending notifications from Firestore
                        val lastTimestamp = sessionManager.getLastNotifiedTimestamp()
                        val snapshot = firestore.collection("notifications")
                            .whereEqualTo("userId", activeUserId)
                            .get()
                            .await()

                        var maxTimestamp = lastTimestamp
                        val allDocs = snapshot.documents.toMutableList()

                        try {
                            val broadcastSnapshot = firestore.collection("notifications")
                                .whereEqualTo("userId", "ALL")
                                .get()
                                .await()
                            allDocs.addAll(broadcastSnapshot.documents)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("NotificationSyncJob", "Broadcast fetch ignored", e)
                        }

                        val installedVer = sessionManager.getAppliedVersion()
                        for (doc in allDocs) {
                            val isRead = doc.getBoolean("isRead") ?: false
                            val timestamp = doc.getLong("timestamp") ?: 0L
                            val title = doc.getString("title") ?: "TontinePay"
                            val message = doc.getString("message") ?: ""
                            val tontineId = doc.getString("tontineId")

                            if (!AppUpdateHelper.isUpdateNotificationRelevant(doc.id, installedVer)) {
                                continue
                            }

                            if (!isRead && timestamp > lastTimestamp && !sessionManager.isNotificationDispatched(doc.id)) {
                                NotificationHelper.showSystemNotification(
                                    context = context,
                                    notificationId = doc.id.hashCode(),
                                    title = title,
                                    message = message,
                                    tontineId = tontineId,
                                    notificationDocId = doc.id
                                )
                                sessionManager.markNotificationDispatched(doc.id)
                                if (timestamp > maxTimestamp) {
                                    maxTimestamp = timestamp
                                }
                            }
                        }
                        if (maxTimestamp > lastTimestamp) {
                            sessionManager.setLastNotifiedTimestamp(maxTimestamp)
                        }

                        // 2. Evaluate scheduled tontine reminders (mid-month, J-7, J-1, unpaid in interval)
                        try {
                            val tontinesSnap = firestore.collection("tontines").get().await()
                            val tontines = mutableListOf<Tontine>()
                            val membersMap = mutableMapOf<String, List<TontineMember>>()
                            val cyclesMap = mutableMapOf<String, List<TontineCycle>>()

                            for (tDoc in tontinesSnap.documents) {
                                val tId = tDoc.id
                                val mSnap = firestore.collection("tontines").document(tId).collection("members").get().await()
                                val mList = mSnap.documents.map { mDoc ->
                                    TontineMember(
                                        id = mDoc.id,
                                        tontineId = tId,
                                        userId = mDoc.getString("userId") ?: "",
                                        fullName = mDoc.getString("fullName") ?: "",
                                        phoneNumber = mDoc.getString("phoneNumber") ?: "",
                                        role = try { MemberRole.valueOf(mDoc.getString("role") ?: "MEMBER") } catch (_: Exception) { MemberRole.MEMBER },
                                        payoutOrder = mDoc.getLong("payoutOrder")?.toInt() ?: 1,
                                        avatarUrl = mDoc.getString("avatarUrl") ?: "",
                                        aliasLabel = mDoc.getString("aliasLabel") ?: "",
                                        isPendingApproval = mDoc.getBoolean("isPendingApproval") ?: false
                                    )
                                }
                                if (mList.none { it.userId == activeUserId && !it.isPendingApproval }) continue
                                membersMap[tId] = mList

                                val cSnap = firestore.collection("tontines").document(tId).collection("cycles").get().await()
                                val cList = cSnap.documents.map { cDoc ->
                                    TontineCycle(
                                        id = cDoc.id,
                                        tontineId = tId,
                                        cycleNumber = cDoc.getLong("cycleNumber")?.toInt() ?: 1,
                                        beneficiaryId = cDoc.getString("beneficiaryId") ?: "",
                                        beneficiaryMemberId = cDoc.getString("beneficiaryMemberId") ?: "",
                                        beneficiaryName = cDoc.getString("beneficiaryName") ?: "",
                                        beneficiaryPhone = cDoc.getString("beneficiaryPhone") ?: "",
                                        dueDate = cDoc.getString("dueDate") ?: "",
                                        status = try { CycleStatus.valueOf(cDoc.getString("status") ?: "ACTIVE") } catch (_: Exception) { CycleStatus.ACTIVE },
                                        potExpected = cDoc.getDouble("potExpected") ?: 0.0,
                                        potCollected = cDoc.getDouble("potCollected") ?: 0.0,
                                        currency = cDoc.getString("currency") ?: (tDoc.getString("currency") ?: "XAF")
                                    )
                                }
                                cyclesMap[tId] = cList

                                tontines.add(
                                    Tontine(
                                        id = tId,
                                        name = tDoc.getString("name") ?: "",
                                        description = tDoc.getString("description") ?: "",
                                        creatorId = tDoc.getString("creatorId") ?: "",
                                        contributionAmount = tDoc.getDouble("contributionAmount") ?: 0.0,
                                        frequency = try { TontineFrequency.valueOf(tDoc.getString("frequency") ?: "MONTHLY") } catch (_: Exception) { TontineFrequency.MONTHLY },
                                        currency = tDoc.getString("currency") ?: "XAF",
                                        inviteCode = tDoc.getString("inviteCode") ?: "",
                                        totalMembers = tDoc.getLong("totalMembers")?.toInt() ?: mList.size,
                                        activeCycleNumber = tDoc.getLong("activeCycleNumber")?.toInt() ?: 1,
                                        totalCycles = tDoc.getLong("totalCycles")?.toInt() ?: mList.size,
                                        startDate = tDoc.getString("startDate") ?: "01 du mois",
                                        endDate = tDoc.getString("endDate") ?: "25 du mois",
                                        latePenaltyFee = tDoc.getDouble("latePenaltyFee") ?: 0.0,
                                        isBeneficiaryExempt = tDoc.getBoolean("isBeneficiaryExempt") ?: true,
                                        coAdminId = tDoc.getString("coAdminId"),
                                        coAdminName = tDoc.getString("coAdminName"),
                                        nextTurnStartDate = tDoc.getString("nextTurnStartDate"),
                                        nextTurnBeneficiaryName = tDoc.getString("nextTurnBeneficiaryName"),
                                        isPendingLaunch = tDoc.getBoolean("isPendingLaunch") ?: false,
                                        autoRotation = tDoc.getBoolean("autoRotation") ?: false,
                                        createdAt = tDoc.getLong("createdAt") ?: 0L
                                    )
                                )
                            }

                            if (tontines.isNotEmpty()) {
                                val activeCycleIds = cyclesMap.values.flatten().filter { it.status == CycleStatus.ACTIVE }.map { it.id }.toSet()
                                val txSnap = firestore.collection("transactions").get().await()
                                val txList = txSnap.documents.mapNotNull { doc ->
                                    val cId = doc.getString("cycleId") ?: ""
                                    if (cId !in activeCycleIds) return@mapNotNull null
                                    val status = try { TransactionStatus.valueOf(doc.getString("status") ?: "PENDING_VALIDATION") } catch (_: Exception) { TransactionStatus.PENDING_VALIDATION }
                                    val amt = doc.getDouble("amount") ?: 0.0
                                    val curr = doc.getString("currency") ?: "XAF"
                                    Transaction(
                                        id = doc.id,
                                        cycleId = cId,
                                        senderId = doc.getString("senderId") ?: "",
                                        senderMemberId = doc.getString("senderMemberId") ?: "",
                                        senderName = doc.getString("senderName") ?: "",
                                        senderPhone = doc.getString("senderPhone") ?: "",
                                        receiverId = doc.getString("receiverId") ?: "",
                                        receiverMemberId = doc.getString("receiverMemberId") ?: "",
                                        receiverName = doc.getString("receiverName") ?: "",
                                        receiverPhone = doc.getString("receiverPhone") ?: "",
                                        amount = amt,
                                        currency = curr,
                                        extractedData = ExtractedReceiptData(
                                            transactionId = doc.getString("transactionId") ?: "",
                                            amount = amt,
                                            currency = curr,
                                            senderPhone = doc.getString("senderPhone") ?: "",
                                            recipientPhone = doc.getString("receiverPhone") ?: "",
                                            provider = doc.getString("provider") ?: "Mobile Money",
                                            timestamp = doc.getString("timestamp") ?: "",
                                            confidence = 0.98f,
                                            rawJson = ""
                                        ),
                                        status = status
                                    )
                                }

                                val dueReminders = TontineReminderEngine.evaluateRemindersForUser(
                                    userId = activeUserId,
                                    tontines = tontines,
                                    cyclesByTontine = cyclesMap,
                                    membersByTontine = membersMap,
                                    transactions = txList,
                                    sessionManager = sessionManager
                                )

                                for (rem in dueReminders) {
                                    sessionManager.markNotificationDispatched(rem.uniqueKey)
                                    NotificationHelper.showSystemNotification(
                                        context = context,
                                        notificationId = rem.uniqueKey.hashCode(),
                                        title = rem.title,
                                        message = rem.message,
                                        tontineId = rem.tontineId,
                                        notificationDocId = rem.uniqueKey
                                    )
                                    // Persist deterministically in Firestore notifications so NotificationCenter shows it
                                    val notifMap = hashMapOf<String, Any>(
                                        "id" to rem.uniqueKey,
                                        "userId" to rem.userId,
                                        "tontineId" to rem.tontineId,
                                        "type" to rem.type.name,
                                        "title" to rem.title,
                                        "message" to rem.message,
                                        "timestamp" to System.currentTimeMillis(),
                                        "isRead" to false
                                    )
                                    firestore.collection("notifications").document(rem.uniqueKey).set(notifMap)
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("NotificationSyncJob", "Scheduled reminder evaluation warning", e)
                        }

                        // 3. Also check for app updates periodically in background
                        try {
                            val updateDoc = firestore.collection("system").document("app_update").get().await()
                            if (updateDoc.exists()) {
                                val latestVer = updateDoc.getString("latestVersion") ?: ""
                                val currentVer = sessionManager.getAppliedVersion()
                                if (latestVer.isNotBlank() && isNewerVersion(latestVer, currentVer)) {
                                    val notifKey = "update_job_$latestVer"
                                    if (!sessionManager.isNotificationDispatched(notifKey)) {
                                        sessionManager.markNotificationDispatched(notifKey)
                                        NotificationHelper.showSystemNotification(
                                            context = context,
                                            notificationId = 99991,
                                            title = "🚀 Mise à jour $latestVer disponible",
                                            message = "Une nouvelle version de TontinePay ($latestVer) est disponible. Appuyez pour télécharger et mettre à jour.",
                                            tontineId = null,
                                            notificationDocId = notifKey
                                        )
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("NotificationSyncJob", "Could not check app_update in background", e)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("NotificationSyncJob", "Error checking background notifications", e)
            } finally {
                if (!isStopped && coroutineContext[Job] === activeJob) {
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        isStopped = true
        activeJob?.cancel()
        return true
    }

    override fun onDestroy() {
        jobScope.cancel()
        super.onDestroy()
    }

    private fun isNewerVersion(serverVer: String, currentVer: String): Boolean {
        return AppUpdateHelper.isNewerVersion(serverVer, currentVer)
    }

    companion object {
        private const val JOB_ID = 8842

        fun schedule(context: Context) {
            try {
                val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                if (scheduler.getPendingJob(JOB_ID) != null) return
                val component = ComponentName(context, TontineNotificationSyncJob::class.java)
                val builder = JobInfo.Builder(JOB_ID, component)
                    .setPeriodic(15 * 60 * 1000L) // Every 15 minutes
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)

                scheduler.schedule(builder.build())
            } catch (e: Exception) {
                Log.e("NotificationSyncJob", "Failed to schedule job", e)
            }
        }
    }
}
