package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.CotisationStatus
import com.example.ui.icons.KeylineIcons
import com.example.ui.theme.AmberGold
import com.example.ui.theme.StatusPendingYellow
import com.example.ui.theme.StatusUnpaidRed
import com.example.ui.theme.StatusValidatedGreen

@Composable
fun StatusBadge(
    status: CotisationStatus,
    modifier: Modifier = Modifier
) {
    val (bgColor, textColor, label, iconRes) = when (status) {
        CotisationStatus.VALIDATED -> Quadruple(
            StatusValidatedGreen.copy(alpha = 0.16f),
            StatusValidatedGreen,
            "Payé",
            KeylineIcons.Check
        )
        CotisationStatus.PENDING -> Quadruple(
            StatusPendingYellow.copy(alpha = 0.16f),
            StatusPendingYellow,
            "En cours",
            KeylineIcons.Hourglass
        )
        CotisationStatus.UNPAID -> Quadruple(
            StatusUnpaidRed.copy(alpha = 0.16f),
            StatusUnpaidRed,
            "À payer",
            KeylineIcons.X
        )
        CotisationStatus.LATE_UNPAID -> Quadruple(
            StatusUnpaidRed.copy(alpha = 0.22f),
            StatusUnpaidRed,
            "En retard",
            KeylineIcons.TriangleAlert
        )
        CotisationStatus.BENEFICIARY_EXEMPT -> Quadruple(
            AmberGold.copy(alpha = 0.18f),
            AmberGold,
            "Bénéficiaire",
            KeylineIcons.StarFill
        )
    }

    Box(
        modifier = modifier
            .background(bgColor, RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                color = textColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
