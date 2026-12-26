package com.ankit.whatsyap

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LinkPanelTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun composeRoot(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group ->
            (0 until group.childCount).firstNotNullOfOrNull { composeRoot(group.getChildAt(it)) }
        }

    private fun button(node: SemanticsNode, label: String): SemanticsNode? =
        node.takeIf {
            SemanticsActions.OnClick in it.config &&
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
        } ?: node.children.firstNotNullOfOrNull { button(it, label) }

    private fun <T : Any> await(what: String, find: () -> T?): T {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            find()?.let { return it }
            Thread.sleep(25)
        }
        error("Timed out waiting for $what")
    }

    @Test fun linkingDialogCanBeCaptured() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val linked = LinkedAccounts(app, scope, WebHost(app, scope))
            controller.get().setContent { WhatsYapTheme { LinkPanel(linked) } }
            val open = await("link button") {
                composeRoot(controller.get().window.decorView)?.let {
                    button(it.semanticsOwner.rootSemanticsNode, app.getString(R.string.link_title))
                }
            }
            open.config[SemanticsActions.OnClick].action?.invoke()
            val window = await("linking dialog") {
                ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window
            }
            assertEquals(0, window.attributes.flags and FLAG_SECURE)
        } finally {
            controller.pause().stop().destroy()
            scope.cancel()
        }
    }
}
