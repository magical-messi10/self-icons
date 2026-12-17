package app.quietrelay.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuietRelayUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun newInstallStartsPausedAndRulesAreEmpty() {
        ui.onNodeWithText("待设置").assertIsDisplayed()
        ui.onNodeWithText("添加设备").assertIsDisplayed()
        ui.onNodeWithTag("tab-rules").performClick()
        ui.onNodeWithText("应用列表").assertIsDisplayed()
        ui.onNodeWithText("已开启 0 个").assertIsDisplayed()
    }

    @Test fun defaultReceiverSetupDoesNotRequireNetworkOrPermission() {
        ui.onNodeWithTag("tab-devices").performClick()
        ui.onNodeWithText("接收设备").assertIsDisplayed()
        ui.onNodeWithText("离线提醒示例").performScrollTo().performClick()
        ui.onNodeWithText("仅提醒模式 · 未发送").assertExists()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithText("添加设备").performScrollTo().assertIsDisplayed()
    }

    @Test fun incompleteDeviceCannotSaveAndBothRoutesAreVisible() {
        ui.onNodeWithText("添加设备").performClick()
        ui.onNodeWithText("添加设备").performClick()
        ui.onNodeWithText("添加接收设备").assertIsDisplayed()
        ui.onNodeWithText("保存").assertIsNotEnabled()
        ui.onNodeWithText("Apple Watch").performClick()
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[1].performTextInput("https://api.day.app/offline_fixture_01/body")
        ui.onNodeWithText("已提取设备 Key").assertExists()
        fields[2].performTextInput("1".repeat(33))
        ui.onNodeWithText("保存").assertIsNotEnabled()
        fields[2].performTextReplacement("1".repeat(32))
        ui.onNodeWithText("保存").assertIsEnabled()
        ui.onNodeWithText("取消").performClick()
    }

    @Test fun smsAlwaysHasAnIndependentEntry() {
        ui.onNodeWithTag("tab-rules").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("短信")
        ui.onNodeWithText("普通短信与验证码").performClick()
        ui.onNodeWithText("转发普通短信").assertExists()
    }

    @Test fun optionalFilteringAndTiming() {
        ui.onNodeWithText("转发时机").performClick()
        ui.onNodeWithText("始终转发").assertExists()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithTag("tab-filters").performClick()
        ui.onNodeWithText("过滤广告").assertIsDisplayed()
        ui.onNodeWithText("自定义关键词").performClick()
        ui.onNodeWithText("每行一项").assertExists()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("屏蔽发件人").assertIsDisplayed()
    }

    @Test fun rulesScreenShowsFilterModesAndListViews() {
        ui.onNodeWithTag("tab-rules").performClick()
        ui.onNodeWithText("白名单").assertIsDisplayed()
        ui.onNodeWithText("黑名单").assertIsDisplayed()
        ui.onNodeWithText("全部允许").assertIsDisplayed()
        ui.onNodeWithText("仅允许").assertIsDisplayed()
        ui.onNodeWithText("已禁止").assertIsDisplayed()
    }
}
