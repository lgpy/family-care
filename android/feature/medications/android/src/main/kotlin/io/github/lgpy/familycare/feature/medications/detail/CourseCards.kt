package io.github.lgpy.familycare.feature.medications.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import io.github.lgpy.familycare.feature.medications.domain.CourseProgress
import io.github.lgpy.familycare.feature.medications.ui.MedsSectionTitle
import io.github.lgpy.familycare.feature.medications.ui.QuantityField
import io.github.lgpy.familycare.feature.medications.ui.doseMoment

/**
 * **Course**: what is left of a treatment that ends, or that it is finished, with
 * "Add more days" opening in place.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CourseSection(
    course: CourseProgress,
    extension: ExtensionState?,
    canExtend: Boolean,
    saving: Boolean,
    onExtend: () -> Unit,
    onDaysChanged: (String) -> Unit,
    onDaysStep: (Int) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    MedsSectionTitle(icon = FcIcons.Event, title = stringResource(R.string.meds_course_title))
    SectionCard {
        val last = doseMoment(course.lastDose.scheduledLocal)
        Text(
            text = if (course.isFinished) {
                stringResource(R.string.meds_course_finished)
            } else {
                pluralStringResource(R.plurals.meds_course_doses_left, course.dosesLeft, course.dosesLeft)
            },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        if (!course.isFinished) CourseBar(course)
        Secondary(
            stringResource(
                if (course.isFinished) R.string.meds_course_last_dose_was else R.string.meds_course_last_dose,
                last,
            ),
        )

        if (!canExtend) return@SectionCard
        if (extension == null) {
            FilledTonalButton(onClick = onExtend, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = stringResource(R.string.meds_course_add_days))
            }
            return@SectionCard
        }

        val days = extension.dayCount
        QuantityField(
            value = extension.days,
            onValueChange = onDaysChanged,
            onStep = onDaysStep,
            unit = pluralStringResource(R.plurals.meds_length_day_unit, days ?: 2),
            enabled = !saving,
            isError = days == null,
            decreaseLabel = stringResource(R.string.meds_length_fewer_days),
            increaseLabel = stringResource(R.string.meds_length_more_days),
        )
        if (days != null) {
            Secondary(
                extension.added?.let {
                    pluralStringResource(
                        R.plurals.meds_course_more_doses,
                        it.count,
                        it.count,
                        doseMoment(it.last.scheduledLocal),
                    )
                } ?: stringResource(R.string.meds_course_add_none),
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onConfirm,
                enabled = extension.added != null && !saving,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = if (days == null) {
                        stringResource(R.string.meds_course_add_days)
                    } else {
                        pluralStringResource(R.plurals.meds_course_add_action, days, days)
                    },
                )
            }
            OutlinedButton(onClick = onCancel, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = stringResource(R.string.cancel))
            }
        }
    }
}

/** How far the treatment is. The count above it says the same in words. */
@Composable
private fun CourseBar(course: CourseProgress) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(1f - course.dosesLeft.toFloat() / course.totalDoses)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary, CircleShape),
        )
    }
}

/**
 * The question a review date asks. "Keep going" and "Stop it" look the same on
 * purpose: the app does not suggest an answer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReviewCard(
    patientName: String,
    saving: Boolean,
    onKeepGoing: () -> Unit,
    onStop: () -> Unit,
    onLater: () -> Unit,
) {
    val colors = FamilyCareTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.attentionContainer,
        contentColor = colors.onAttentionContainer,
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.meds_review_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.meds_review_body, patientName),
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    R.string.meds_review_keep to onKeepGoing,
                    R.string.meds_review_stop to onStop,
                    R.string.meds_review_later to onLater,
                ).forEach { (label, action) ->
                    OutlinedButton(
                        onClick = action,
                        enabled = !saving,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onAttentionContainer),
                        border = BorderStroke(1.dp, colors.attentionAccent),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(text = stringResource(label)) }
                }
            }
        }
    }
}

@Composable
private fun Secondary(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}