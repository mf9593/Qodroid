package com.pxkf.qodroid.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pxkf.qodroid.R
import com.pxkf.qodroid.ui.components.PodroidSectionLabel
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.theme.PodroidTokens

/**
 * Changelog page, reached from the About page.
 *
 * Its own destination rather than a block on About: that page is the reference
 * sheet for the build in front of you, and a long change list does not belong
 * competing with it for the first screenful. A page keeps both complete without
 * either one truncating the other.
 *
 * [entries] is data, not UI: the version label and its items are resource ids,
 * so adding a release means appending a section here and the page grows to fit.
 * Newest first, matching how a changelog is actually read.
 */
@Composable
fun ChangelogScreen(onNavigateBack: () -> Unit) {
    Scaffold(
        topBar = {
            PodroidTopBar(
                title = stringResource(R.string.about_changelog_title),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(
                    start = PodroidTokens.Spacing.LG,
                    top = PodroidTokens.Spacing.SM,
                    end = PodroidTokens.Spacing.LG,
                    bottom = PodroidTokens.Spacing.XL2,
                ),
            verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.SM),
        ) {
            entries.forEach { (titleRes, items) ->
                ChangelogEntry(
                    title = stringResource(titleRes),
                    items = items,
                )
            }
        }
    }
}

/**
 * One release: a version label, then the changes as plain lines.
 *
 * No dividers between items — the items are short and a line for each would add
 * visual noise that reads as more important than it is.
 */
@Composable
private fun ChangelogEntry(
    title: String,
    items: List<Int>,
) {
    PodroidSectionLabel(title)
    Column(verticalArrangement = Arrangement.spacedBy(PodroidTokens.Spacing.XS)) {
        items.forEach { res ->
            Text(
                text = stringResource(res),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Every release in this app, newest first. */
private val entries: List<Pair<Int, List<Int>>> = listOf(
    R.string.changelog_210_title to listOf(
        R.string.changelog_210_1,
        R.string.changelog_210_2,
        R.string.changelog_210_3,
    ),
    R.string.changelog_209_title to listOf(
        R.string.changelog_209_1,
        R.string.changelog_209_2,
        R.string.changelog_209_3,
        R.string.changelog_209_4,
        R.string.changelog_209_5,
        R.string.changelog_209_6,
        R.string.changelog_209_7,
        R.string.changelog_209_8,
        R.string.changelog_209_9,
        R.string.changelog_209_10,
        R.string.changelog_209_11,
        R.string.changelog_209_12,
        R.string.changelog_209_13,
    ),
    R.string.changelog_208_title to listOf(
        R.string.changelog_208_1,
        R.string.changelog_208_2,
        R.string.changelog_208_3,
        R.string.changelog_208_4,
        R.string.changelog_208_5,
        R.string.changelog_208_6,
        R.string.changelog_208_7,
        R.string.changelog_208_8,
    ),
    R.string.changelog_207_title to listOf(
        R.string.changelog_207_1,
        R.string.changelog_207_2,
        R.string.changelog_207_3,
        R.string.changelog_207_4,
        R.string.changelog_207_5,
        R.string.changelog_207_6,
        R.string.changelog_207_7,
        R.string.changelog_207_8,
        R.string.changelog_207_9,
        R.string.changelog_207_10,
        R.string.changelog_207_11,
        R.string.changelog_207_12,
    ),
    R.string.changelog_206_title to listOf(
        R.string.changelog_206_1,
        R.string.changelog_206_2,
        R.string.changelog_206_3,
        R.string.changelog_206_4,
        R.string.changelog_206_5,
        R.string.changelog_206_6,
        R.string.changelog_206_7,
        R.string.changelog_206_8,
        R.string.changelog_206_9,
        R.string.changelog_206_10,
        R.string.changelog_206_11,
        R.string.changelog_206_12,
        R.string.changelog_206_13,
        R.string.changelog_206_14,
        R.string.changelog_206_15,
        R.string.changelog_206_16,
    ),
    R.string.changelog_205_title to listOf(
        R.string.changelog_205_1,
        R.string.changelog_205_2,
        R.string.changelog_205_3,
        R.string.changelog_205_4,
        R.string.changelog_205_5,
        R.string.changelog_205_6,
        R.string.changelog_205_7,
        R.string.changelog_205_8,
        R.string.changelog_205_9,
        R.string.changelog_205_10,
        R.string.changelog_205_11,
        R.string.changelog_205_12,
        R.string.changelog_205_13,
    ),
    R.string.changelog_204_title to listOf(
        R.string.changelog_204_1,
        R.string.changelog_204_2,
        R.string.changelog_204_3,
        R.string.changelog_204_4,
        R.string.changelog_204_5,
        R.string.changelog_204_6,
        R.string.changelog_204_7,
        R.string.changelog_204_8,
        R.string.changelog_204_9,
        R.string.changelog_204_10,
        R.string.changelog_204_11,
        R.string.changelog_204_12,
        R.string.changelog_204_13,
        R.string.changelog_204_14,
        R.string.changelog_204_15,
        R.string.changelog_204_16,
        R.string.changelog_204_17,
        R.string.changelog_204_18,
        R.string.changelog_204_19,
        R.string.changelog_204_20,
    ),
    R.string.changelog_203_title to listOf(
        R.string.changelog_203_1,
        R.string.changelog_203_2,
        R.string.changelog_203_3,
        R.string.changelog_203_4,
        R.string.changelog_203_5,
        R.string.changelog_203_6,
        R.string.changelog_203_7,
        R.string.changelog_203_8,
        R.string.changelog_203_9,
    ),
    R.string.changelog_202_title to listOf(
        R.string.changelog_202_1,
        R.string.changelog_202_2,
        R.string.changelog_202_3,
        R.string.changelog_202_4,
        R.string.changelog_202_5,
        R.string.changelog_202_6,
        R.string.changelog_202_7,
        R.string.changelog_202_8,
        R.string.changelog_202_9,
        R.string.changelog_202_10,
        R.string.changelog_202_11,
        R.string.changelog_202_12,
        R.string.changelog_202_13,
        R.string.changelog_202_14,
        R.string.changelog_202_15,
        R.string.changelog_202_16,
    ),
    R.string.changelog_201_title to listOf(
        R.string.changelog_201_1,
        R.string.changelog_201_2,
        R.string.changelog_201_3,
        R.string.changelog_201_4,
        R.string.changelog_201_5,
        R.string.changelog_201_6,
        R.string.changelog_201_7,
        R.string.changelog_201_8,
        R.string.changelog_201_9,
        R.string.changelog_201_10,
        R.string.changelog_201_11,
        R.string.changelog_201_12,
        R.string.changelog_201_13,
        R.string.changelog_201_14,
    ),
    R.string.changelog_200_title to listOf(
        R.string.changelog_200_3,
        R.string.changelog_200_4,
        R.string.changelog_200_5,
        R.string.changelog_200_7,
        R.string.changelog_200_8,
        R.string.changelog_200_12,
        R.string.changelog_200_13,
        R.string.changelog_200_15,
        R.string.changelog_200_16,
        R.string.changelog_200_17,
    ),
)
