package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.CotisationStatus
import com.example.model.User
import com.example.ui.MemberCotisationStatus
import com.example.ui.icons.KeylineIcons
import com.example.ui.theme.*

@Composable
fun MatrixGrid(
    matrix: List<MemberCotisationStatus>,
    currentUser: User,
    onUploadProofClick: () -> Unit,
    onViewProofClick: (String) -> Unit,
    isPendingLaunch: Boolean = false,
    modifier: Modifier = Modifier
) {
    val validatedCount = matrix.count { it.status == CotisationStatus.VALIDATED }
    val pendingCount = matrix.count { it.status == CotisationStatus.PENDING }
    val unpaidCount = matrix.count { it.status == CotisationStatus.UNPAID || it.status == CotisationStatus.LATE_UNPAID }
    val allMembers = matrix.map { it.member }
    val highlightedBeneficiary = matrix.firstOrNull { it.isCurrentBeneficiary || it.status == CotisationStatus.BENEFICIARY_EXEMPT }
    val nextBeneficiary = matrix.firstOrNull { it.isNextBeneficiary }

    Column(modifier = modifier.fillMaxWidth()) {
        // Section Title & Stats summary pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Suivi des cotisations",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            Spacer(modifier = Modifier.width(8.dp))

            if (isPendingLaunch) {
                Surface(
                    color = lerp(MaterialTheme.colorScheme.surface, AmberGold, 0.16f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "Lancement en attente",
                        color = AmberGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatPill(count = validatedCount, color = StatusValidatedGreen, label = "Validé")
                    StatPill(count = pendingCount, color = StatusPendingYellow, label = "Attente")
                    StatPill(count = unpaidCount, color = StatusUnpaidRed, label = "Retard")
                }
            }
        }

        // Bénéficiaire mis en exergue dans la cotisation
        if (!isPendingLaunch && highlightedBeneficiary != null) {
            Spacer(modifier = Modifier.height(10.dp))
            val receiverName = highlightedBeneficiary.member.getPartDisplayName(allMembers)
            val isSelfReceiver = highlightedBeneficiary.member.userId == currentUser.id
            val highlightedBg = lerp(MaterialTheme.colorScheme.surface, AmberGold, 0.12f)
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("highlighted_beneficiary_card"),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = highlightedBg),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                border = BorderStroke(1.5.dp, AmberGold)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(AmberGold),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = highlightedBeneficiary.member.fullName.take(2).uppercase(),
                                    color = Color.White,
                                    fontWeight = FontWeight.Black,
                                    fontSize = 13.sp
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(KeylineIcons.StarFill),
                                        contentDescription = null,
                                        tint = AmberGold,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "Bénéficiaire de ce tour",
                                        color = AmberGold,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = if (isSelfReceiver) "$receiverName (Vous)" else receiverName,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = lerp(highlightedBg, AmberGold, 0.22f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "Tour #${highlightedBeneficiary.member.payoutOrder}",
                                color = AmberGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (nextBeneficiary != null) {
                        Text(
                            text = "Prochain tour : ${nextBeneficiary.member.getPartDisplayName(allMembers)} (#${nextBeneficiary.member.payoutOrder})",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Member Cotisation Cards
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            matrix.forEach { item ->
                val isSelf = item.member.userId == currentUser.id
                val isCurrentReceiver = item.isCurrentBeneficiary || item.status == CotisationStatus.BENEFICIARY_EXEMPT

                // Use opaque blended colors so Card elevation/border never bleeds gray through translucent fills
                val cardContainerColor = when {
                    isCurrentReceiver && !isPendingLaunch -> lerp(MaterialTheme.colorScheme.surface, AmberGold, 0.08f)
                    isSelf -> lerp(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.primary, 0.05f)
                    else -> MaterialTheme.colorScheme.surface
                }
                val cardBorder = when {
                    isCurrentReceiver && !isPendingLaunch -> BorderStroke(1.5.dp, AmberGold)
                    isSelf -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                    else -> BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                }
                val avatarBg = lerp(
                    cardContainerColor,
                    when {
                        isCurrentReceiver && !isPendingLaunch -> AmberGold
                        item.status == CotisationStatus.VALIDATED -> StatusValidatedGreen
                        item.status == CotisationStatus.PENDING -> StatusPendingYellow
                        item.status == CotisationStatus.UNPAID -> StatusUnpaidRed
                        item.status == CotisationStatus.LATE_UNPAID -> StatusUnpaidRed
                        else -> AmberGold
                    },
                    when {
                        item.status == CotisationStatus.LATE_UNPAID -> 0.24f
                        else -> 0.16f
                    }
                )
                val avatarTint = when {
                    isCurrentReceiver && !isPendingLaunch -> AmberGold
                    item.status == CotisationStatus.VALIDATED -> StatusValidatedGreen
                    item.status == CotisationStatus.PENDING -> StatusPendingYellow
                    item.status == CotisationStatus.UNPAID -> StatusUnpaidRed
                    item.status == CotisationStatus.LATE_UNPAID -> StatusUnpaidRed
                    else -> AmberGold
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("member_matrix_card_${item.member.id}"),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = cardContainerColor),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = cardBorder
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            // Left: Avatar + Name & Subtitle/Badges
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(avatarBg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = item.member.fullName.take(2).uppercase(),
                                        color = avatarTint,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = item.member.getPartDisplayName(allMembers),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = if (item.transaction != null) {
                                                "${item.transaction.extractedData.provider} • ${item.transaction.extractedData.transactionId.take(10)}..."
                                            } else {
                                                "Tour #${item.member.payoutOrder}"
                                            },
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )

                                        if (isSelf) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    text = "Moi",
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }

                                        if (isCurrentReceiver && !isPendingLaunch && item.status != CotisationStatus.BENEFICIARY_EXEMPT) {
                                            Surface(
                                                color = AmberGold.copy(alpha = 0.18f),
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                ) {
                                                    Icon(
                                                        painter = painterResource(KeylineIcons.StarFill),
                                                        contentDescription = null,
                                                        tint = AmberGold,
                                                        modifier = Modifier.size(10.dp)
                                                    )
                                                    Text(
                                                        text = "Bénéficiaire",
                                                        color = AmberGold,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            }
                                        } else if (item.isNextBeneficiary && !isPendingLaunch) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    text = "Suivant",
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            // Right: Status badge only — zero crowding, zero wrapping!
                            if (isPendingLaunch) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = "En attente",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            } else {
                                StatusBadge(status = item.status)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatPill(count: Int, color: Color, label: String) {
    Surface(
        color = lerp(MaterialTheme.colorScheme.surface, color, 0.14f),
        shape = RoundedCornerShape(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "$count",
                color = color,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
