package io.github.lgpy.familycare.core.ui.components

import androidx.compose.ui.unit.dp

/**
 * Top padding for a pushed screen's title block, so the back/close icon's
 * glyph centres on the title's FIRST line (docs/ux/mockups/header-navigation.html).
 *
 * The header row is `Row(verticalAlignment = Alignment.Top)`: the 48 dp icon
 * button puts its 24 dp glyph's centre 24 dp below the row top. This padding
 * puts the title's first-line centre at the same height — (48 dp − line
 * height) / 2 with Material's line heights at the default font scale. A
 * one-line title keeps its exact previous position, because centring it
 * against the 48 dp button already placed its top at this padding; only a
 * wrapping title changes, and the glyph then stays beside its first line
 * instead of floating between the lines.
 */
val HeadlineSmallTitleTopPadding = 8.dp

/** See [HeadlineSmallTitleTopPadding]; for headlineMedium titles (36 sp line height). */
val HeadlineMediumTitleTopPadding = 6.dp
