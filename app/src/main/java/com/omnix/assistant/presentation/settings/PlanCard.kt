package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnix.assistant.R
import com.omnix.assistant.core.payments.planRank
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme

/** Тариф человека: название, до какого числа и вход в «Тарифы». Остатки дня показывает выбор модели в чате. */
@Composable
fun PlanCard(planId: String, status: String, onOpenTariffs: () -> Unit, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    val paid = planRank(planId) > 0
    Column(
        modifier = modifier
            .fillMaxWidth()
            .omnixCard()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.plan_card_label),
                style = OmnixTheme.typography.subheadline,
                color = colors.textSecondary
            )
            Text(
                text = planDisplayName(planId),
                style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
                color = colors.textPrimary
            )
            Text(text = status, style = TextStyle(fontFamily = OmnixSans, fontSize = 13.sp), color = colors.textSecondary)
        }
        OmnixPrimaryButton(
            text = stringResource(if (paid) R.string.plan_card_change else R.string.plan_card_buy),
            onClick = onOpenTariffs,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Название тарифа для интерфейса: id плана с заглавной, пустой id — Free. */
@Composable
internal fun planDisplayName(planId: String): String = when (planRank(planId)) {
    2 -> stringResource(R.string.plan_name_max)
    1 -> stringResource(R.string.plan_name_pro)
    else -> stringResource(R.string.plan_name_free)
}
