package app.sharehop

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.sharehop.core.model.FsEntry
import app.sharehop.transfer.Conflict
import app.sharehop.transfer.ConflictAction
import app.sharehop.transfer.ConflictDecision
import app.sharehop.transfer.JobState
import app.sharehop.transfer.TransferJob
import app.sharehop.transfer.TransferMode
import app.sharehop.transfer.ConflictPolicy
import app.sharehop.ui.ConflictDialog
import app.sharehop.ui.common.EmptyState
import app.sharehop.ui.theme.ShareHopTheme
import app.sharehop.ui.transfers.JobCard
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Stateless component tests: no Hilt, no device storage, no network. */
class ComponentUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun conflictDialogReportsChosenAction() {
        var got: ConflictDecision? = null
        val c = Conflict(1, 1, "a.txt", FsEntry("1", "a.txt", false, 5), FsEntry("2", "a.txt", false, 9))
        rule.setContent { ShareHopTheme { ConflictDialog(c) { got = it } } }
        rule.onNodeWithText("Keep both").performClick()
        assertEquals(ConflictAction.RENAME, got?.action)
    }

    @Test fun emptyStateShowsMessage() {
        rule.setContent { ShareHopTheme { EmptyState(androidx.compose.material.icons.Icons.Default.Folder, "This folder is empty") } }
        rule.onNodeWithText("This folder is empty").assertIsDisplayed()
    }

    @Test fun failedJobOffersRetry() {
        var retried = false
        val job = TransferJob(id = 7, title = "Copy 3 item(s)", mode = TransferMode.COPY, srcFsId = "local", srcParentId = "", destFsId = "smb:1", destDirId = "", destLabel = "NAS", policy = ConflictPolicy.ASK, state = JobState.COMPLETED_WITH_ERRORS, failedItems = 1, createdAt = 0)
        rule.setContent { ShareHopTheme { JobCard(job, null, {}, {}, {}, { retried = true }, {}, {}) } }
        rule.onNodeWithText("Retry failed").performClick()
        assertEquals(true, retried)
    }
}

/** App-level navigation. Needs an emulator/device. */
@HiltAndroidTest
class NavigationTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    @Test fun bottomBarSwitchesBetweenAllFiveSections() {
        hilt.inject()
        for (label in listOf("Files", "Network", "Transfers", "Settings", "Home")) {
            rule.onNodeWithText(label).performClick()
        }
        rule.onNodeWithText("Connect to server").assertIsDisplayed()
    }

    @Test fun themeSwitchIsReachable() {
        rule.onNodeWithText("Settings").performClick()
        rule.onNodeWithText("Dark").performClick()
        rule.onNodeWithText("Appearance").assertIsDisplayed()
    }
}
