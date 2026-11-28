package com.homebase.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.homebase.android.ui.components.HbSegmented
import com.homebase.android.ui.theme.HomeBaseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #641: HbSegmented exposes tab role + selected state to TalkBack and keeps long labels on one line when asked (maxLines = 1, person filter). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measuring, so a too-long label actually overflows
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class HbSegmentedTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var selected by mutableIntStateOf(0)
    private val longName = "Maximilian-Alexander Mustermann-Schmidt"

    private fun show() = composeRule.setContent {
        HomeBaseTheme {
            HbSegmented(
                options = listOf("Alle", longName, "Lea"),
                selectedIndex = selected,
                onSelect = { selected = it },
                modifier = Modifier.width(320.dp),
                maxLines = 1,
            )
        }
    }

    // the selectable sits on the item Row, which merges its Text into one node
    private fun item(label: String) = composeRule.onNodeWithText(label, useUnmergedTree = false)

    @Test
    fun `items carry tab role and selected state, clicking moves the selection`() {
        show()
        item("Alle").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
        item("Lea").assertIsNotSelected()
        item("Lea").performClick()
        assertEquals(2, selected)
        item("Lea").assertIsSelected()
        item("Alle").assertIsNotSelected()
    }

    @Test
    fun `a long label stays on one line`() {
        show()
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(longName, useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        assertEquals(1, layout.lineCount)
        // it really was too long and got cut (ellipsis), not merely short enough to fit
        assertEquals(true, layout.didOverflowWidth || layout.multiParagraph.didExceedMaxLines)
    }
}
