package com.example.service

import com.example.data.SessionManager
import com.example.data.TontineDateHelper
import com.example.model.*
import java.util.Calendar

data class ScheduledReminderNotification(
    val uniqueKey: String,
    val userId: String,
    val tontineId: String,
    val type: NotificationType,
    val title: String,
    val message: String
)

object TontineReminderEngine {

    fun evaluateRemindersForUser(
        userId: String,
        tontines: List<Tontine>,
        cyclesByTontine: Map<String, List<TontineCycle>>,
        membersByTontine: Map<String, List<TontineMember>>,
        transactions: List<Transaction>,
        sessionManager: SessionManager,
        nowMillis: Long = System.currentTimeMillis()
    ): List<ScheduledReminderNotification> {
        return evaluateRemindersForUser(
            userId = userId,
            tontines = tontines,
            cyclesByTontine = cyclesByTontine,
            membersByTontine = membersByTontine,
            transactions = transactions,
            isAlreadyDispatched = { key -> sessionManager.isNotificationDispatched(key) },
            nowMillis = nowMillis
        )
    }

    fun evaluateRemindersForUser(
        userId: String,
        tontines: List<Tontine>,
        cyclesByTontine: Map<String, List<TontineCycle>>,
        membersByTontine: Map<String, List<TontineMember>>,
        transactions: List<Transaction>,
        isAlreadyDispatched: (String) -> Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): List<ScheduledReminderNotification> {
        if (userId.isBlank()) return emptyList()

        val result = mutableListOf<ScheduledReminderNotification>()
        val todayCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val year = todayCal.get(Calendar.YEAR)
        val month = todayCal.get(Calendar.MONTH) + 1
        val dayOfMonth = todayCal.get(Calendar.DAY_OF_MONTH)
        val todayKey = "${year}_${month}_${dayOfMonth}"

        for (tontine in tontines) {
            val allMembers = (membersByTontine[tontine.id] ?: emptyList()).filter { !it.isPendingApproval }
            val userSlots = allMembers.filter { it.userId == userId }
            if (userSlots.isEmpty()) continue

            val cycles = cyclesByTontine[tontine.id] ?: emptyList()
            val activeCycle = cycles.find { it.status == CycleStatus.ACTIVE } ?: cycles.lastOrNull()
            val turnDateStr = TontineDateHelper.resolveTurnDateString(tontine, activeCycle)
            val turnCal = TontineDateHelper.parseTontineDate(turnDateStr, nowMillis)
            val daysUntilTurn = turnCal?.let { TontineDateHelper.daysBetweenCalendarDays(nowMillis, it.timeInMillis) }

            val turnNum = activeCycle?.cycleNumber ?: tontine.activeCycleNumber
            val beneficiaryLabel = activeCycle?.beneficiaryName?.ifBlank { null }
                ?: tontine.nextTurnBeneficiaryName
                ?: allMembers.sortedBy { it.payoutOrder }.firstOrNull()?.getPartDisplayName(allMembers)
                ?: "Bénéficiaire"
            val amountLabel = "${tontine.contributionAmount.toInt()} ${tontine.currency}"

            // 1. Rappel de milieu de mois (autour du 15 du mois) selon la date de tour définie
            if (dayOfMonth in 14..16) {
                val midMonthKey = "rem_mid_${tontine.id}_${userId}_${year}_$month"
                if (!isAlreadyDispatched(midMonthKey)) {
                    result.add(
                        ScheduledReminderNotification(
                            uniqueKey = midMonthKey,
                            userId = userId,
                            tontineId = tontine.id,
                            type = NotificationType.DEADLINE,
                            title = "📅 Rappel de mi-mois : ${tontine.name}",
                            message = "Point de mi-mois pour '${tontine.name}' : le prochain tour (#$turnNum) est fixé au $turnDateStr. Bénéficiaire : $beneficiaryLabel (Cotisation : $amountLabel)."
                        )
                    )
                }
            }

            // 2. Rappel une semaine avant le prochain tour (J-7)
            if (daysUntilTurn != null && daysUntilTurn in 6..7) {
                val sanitizedDate = turnDateStr.replace(Regex("[^A-Za-z0-9]"), "_")
                val j7Key = "rem_j7_${tontine.id}_${activeCycle?.id ?: turnNum}_${userId}_$sanitizedDate"
                if (!isAlreadyDispatched(j7Key)) {
                    result.add(
                        ScheduledReminderNotification(
                            uniqueKey = j7Key,
                            userId = userId,
                            tontineId = tontine.id,
                            type = NotificationType.DEADLINE,
                            title = "⏳ Dans une semaine : ${tontine.name}",
                            message = "Le tour #$turnNum de '${tontine.name}' aura lieu dans $daysUntilTurn jours (le $turnDateStr). Bénéficiaire : $beneficiaryLabel."
                        )
                    )
                }
            }

            // 3. Rappel la veille du prochain tour (J-1)
            if (daysUntilTurn != null && daysUntilTurn == 1L) {
                val sanitizedDate = turnDateStr.replace(Regex("[^A-Za-z0-9]"), "_")
                val j1Key = "rem_j1_${tontine.id}_${activeCycle?.id ?: turnNum}_${userId}_$sanitizedDate"
                if (!isAlreadyDispatched(j1Key)) {
                    result.add(
                        ScheduledReminderNotification(
                            uniqueKey = j1Key,
                            userId = userId,
                            tontineId = tontine.id,
                            type = NotificationType.DEADLINE,
                            title = "🔔 Demain c'est le tour ! (${tontine.name})",
                            message = "La veille du tour #$turnNum : échéance demain ($turnDateStr) pour '${tontine.name}'. Bénéficiaire : $beneficiaryLabel."
                        )
                    )
                }
            }

            // 4. Notification ciblée aux membres n'ayant pas encore cotisé dans l'intervalle de cotisation
            if (!tontine.isEffectivelyPending && activeCycle != null) {
                val inInterval = TontineDateHelper.isWithinContributionInterval(
                    todayMillis = nowMillis,
                    startDateStr = tontine.startDate,
                    dueDateStr = turnDateStr
                )
                if (inInterval) {
                    val cycleTxns = transactions.filter { it.cycleId == activeCycle.id }
                    val unpaidSlots = userSlots.filter { slot ->
                        val isBeneficiarySlot = if (activeCycle.beneficiaryMemberId.isNotBlank()) {
                            slot.id == activeCycle.beneficiaryMemberId
                        } else {
                            slot.id == activeCycle.beneficiaryId ||
                                (slot.userId == activeCycle.beneficiaryId && allMembers.count { it.userId == slot.userId } == 1)
                        }
                        if (tontine.isBeneficiaryExempt && isBeneficiarySlot) {
                            false
                        } else {
                            val hasPaidOrPending = cycleTxns.any { txn ->
                                val matchesSlot = if (txn.senderMemberId.isNotBlank()) {
                                    txn.senderMemberId == slot.id
                                } else {
                                    txn.senderId == slot.userId && allMembers.count { it.userId == slot.userId } == 1
                                }
                                matchesSlot && (
                                    txn.status == TransactionStatus.VALIDATED ||
                                        txn.status == TransactionStatus.PENDING_VALIDATION ||
                                        txn.status == TransactionStatus.PENDING_AI
                                    )
                            }
                            !hasPaidOrPending
                        }
                    }

                    for (slot in unpaidSlots) {
                        val unpaidKey = "rem_unpaid_${tontine.id}_${activeCycle.id}_${slot.id}_$todayKey"
                        if (!isAlreadyDispatched(unpaidKey)) {
                            val slotLabel = if (userSlots.size > 1) " (${slot.getPartDisplayName(allMembers)})" else ""
                            result.add(
                                ScheduledReminderNotification(
                                    uniqueKey = unpaidKey,
                                    userId = userId,
                                    tontineId = tontine.id,
                                    type = NotificationType.DEADLINE,
                                    title = "💳 Cotisation en attente : ${tontine.name}",
                                    message = "Rappel ciblé$slotLabel : votre cotisation de $amountLabel pour le Tour #${activeCycle.cycleNumber} (période ${tontine.startDate} au $turnDateStr) n'a pas encore été enregistrée."
                                )
                            )
                        }
                    }
                }
            }
        }

        return result
    }
}
