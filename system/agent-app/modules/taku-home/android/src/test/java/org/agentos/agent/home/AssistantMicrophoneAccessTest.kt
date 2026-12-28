package org.agentos.agent.home

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.UserManager
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.agentos.agent.home.assistant.*
import org.agentos.agent.home.island.IslandPublisherService
import org.agentos.agent.home.island.VoiceSetupPrompt
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/** ONB-005: without Taku Audio's microphone permission no voice entry opens, and the island offers it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class AssistantMicrophoneAccessTest {
  private val app = RuntimeEnvironment.getApplication()
  private val session = AssistantSession.get(app)
  private val state get() = session.state.value

  @Before fun readyPhoneWithTakuAudio() {
    Settings.Global.putInt(app.contentResolver, Settings.Global.DEVICE_PROVISIONED, 1)
    Settings.Secure.putInt(app.contentResolver, DeviceSetup.USER_SETUP_COMPLETE, 1)
    shadowOf(app.getSystemService(UserManager::class.java)!!).setUserUnlocked(true)
    microphone(granted = false)
  }

  @After fun finish() {
    ReflectionHelpers.getField<CoroutineScope>(session, "scope").cancel()
    ReflectionHelpers.setStaticField(AssistantSession::class.java, "instance", null)
  }

  private fun microphone(granted: Boolean) {
    val packages = shadowOf(app.packageManager)
    packages.installPackage(PackageInfo().apply {
      packageName = AUDIO
      requestedPermissions = arrayOf(Manifest.permission.RECORD_AUDIO)
      requestedPermissionsFlags = intArrayOf(if (granted) PackageInfo.REQUESTED_PERMISSION_GRANTED else 0)
    })
    packages.addServiceIfNotPresent(ComponentName(AUDIO, "$AUDIO.AudioEngineService"))
  }

  private fun assertAsksForTheMicrophone() {
    assertEquals(AssistantSession.VOICE_PERMISSION_REQUIRED, state.error)
    assertEquals("PERMISSION_DENIED", state.voiceFailure)
    assertEquals(IslandMode.Expanded, state.island)
    assertFalse(session.voiceStartPending)
    assertEquals("nothing records", VoicePhase.Idle, session.voice.state.value.phase)
  }

  @Test fun aHoldEndsAtOnceAndAsksForTheMicrophone() {
    session.beginDesktopHold()
    assertAsksForTheMicrophone()
    assertEquals("the voice page and its arcs never open", EntryMode.None, state.entry)
    assertFalse(session.gesture.held)
  }

  @Test fun slidingToKeepTalkingAfterTheRefusalOpensNoLiveTalk() {
    session.beginDesktopHold()
    // The finger is still down: it slides over the Keep talking arc and lifts there.
    val arcs = org.agentos.agent.home.ui.assistant.VoiceArcs(1080f, 2400f, app.resources.displayMetrics.density)
    val arc = arcs.point(arcs.rightLabel)
    assertFalse("no haptic for an arc that is not shown", session.moveHold(arc.x, arc.y, 1080f, 2400f))
    session.releaseHold()
    assertNull(session.liveState.value)
    assertNull(shadowOf(app).nextStartedActivity)
    assertAsksForTheMicrophone()
  }

  @Test fun theVoiceAssistEntryOpensNoLiveTalk() {
    // HomeActivity.requestAssistant: both calls run before the Audio Engine could answer.
    session.beginDesktopHold()
    session.keepTalking()
    assertNull(session.liveState.value)
    assertNull(shadowOf(app).nextStartedActivity)
    assertAsksForTheMicrophone()
  }

  @Test fun aPermissionLostDuringTheHoldStillStopsKeepTalking() {
    microphone(granted = true)
    session.beginDesktopHold()
    assertTrue(session.gesture.held)
    microphone(granted = false)
    session.keepTalking()
    assertNull(session.liveState.value)
    assertNull(shadowOf(app).nextStartedActivity)
    assertEquals(EntryMode.None, state.entry)
    assertAsksForTheMicrophone()
  }

  @Test fun dictationAsksForTheMicrophoneAndKeepsTheTextField() {
    session.open(EntryMode.Text)
    session.startDictation()
    assertAsksForTheMicrophone()
    assertEquals(EntryMode.Text, state.entry)
  }

  @Test fun liveTalkFromAChatIsRefusedBeforeItBegins() {
    val chat = ChatVoiceSession.get(app)
    ReflectionHelpers.getField<MutableSet<Activity>>(session, "startedChats").add(Robolectric.buildActivity(Activity::class.java).get())
    chat.enter("owner", "")
    try {
      assertEquals("PERMISSION_DENIED", assertThrows(AssistantException::class.java) { session.startLiveTalk("") }.code)
      assertNull("no call, so New task creates no conversation", session.liveState.value)
    } finally {
      chat.leave("owner")
    }
  }

  @Test fun followingThePromptClearsItAndTheNextHoldStarts() {
    session.beginDesktopHold()
    session.clearVoiceSetupError(AssistantSession.VOICE_FAL_KEY_MISSING)
    assertAsksForTheMicrophone()
    session.clearVoiceSetupError(AssistantSession.VOICE_PERMISSION_REQUIRED)
    assertNull(state.error)
    assertEquals(IslandMode.Hidden, state.island)
    microphone(granted = true)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1)) // a new press starts later than the refused one
    session.beginDesktopHold()
    assertNull(state.error)
    assertEquals(EntryMode.Voice, state.entry)
    assertTrue(session.gesture.held)
  }

  @Test fun allowMicrophoneAsksThroughTakuAudioAndClearsThePrompt() {
    session.beginDesktopHold()
    val page = Robolectric.buildActivity(MicrophoneAccessActivity::class.java, MicrophoneAccessActivity.intent(app)).create().get()
    val request = shadowOf(page).nextStartedActivity
    assertEquals(ComponentName(AUDIO, "$AUDIO.AudioPermissionActivity"), request.component)
    assertArrayEquals(arrayOf(Manifest.permission.RECORD_AUDIO), request.getStringArrayExtra("permissions"))
    assertTrue(page.isFinishing)
    assertNull(state.error)
    assertEquals(IslandMode.Hidden, state.island)
  }

  @Test fun theIslandCardShowsAnAllowMicrophoneButton() {
    session.beginDesktopHold()
    val card = Robolectric.buildService(IslandPublisherService::class.java).get().assistantCard(state, session.voice.state.value, null)
    // SystemUI draws a button for each suggestion, titled and run by the action of the same id.
    val suggestions = card.payload.getJSONObject("expanded").getJSONObject("assistant").getJSONArray("suggestions")
    assertEquals(listOf("microphone"), List(suggestions.length()) { suggestions.getString(it) })
    val button = card.actions.getParcelable("microphone", Notification.Action::class.java)!!
    assertEquals("Allow microphone", button.title)
    assertEquals(ComponentName(app, MicrophoneAccessActivity::class.java), shadowOf(button.actionIntent).savedIntent.component)
  }

  @Test fun everyVoiceSetupButtonHasAnIdSystemUiAccepts() {
    val service = Robolectric.buildService(IslandPublisherService::class.java).get()
    val ids = VoiceSetupPrompt.entries.map { prompt ->
      val card = service.assistantCard(AssistantState(error = prompt.error), VoiceState(), null)
      val suggestions = card.payload.getJSONObject("expanded").getJSONObject("assistant").getJSONArray("suggestions")
      assertEquals(1, suggestions.length())
      suggestions.getString(0).also { assertEquals(prompt.actionLabel, card.actions.getParcelable(it, Notification.Action::class.java)!!.title) }
    }
    assertEquals(listOf("fal_key", "microphone"), ids)
    // The rule of IslandPayload.validKey in system/island; one bad id rejects the whole card.
    for (id in ids) assertTrue(id, id.matches(Regex("[a-z][a-z0-9_]{0,31}")))
  }

  @Test fun everyRefusalAsksTheIslandToExpandAgain() {
    session.beginDesktopHold()
    val first = state.expansionRequest
    // The user folds the card in SystemUI, which leaves this session's own request at Expanded.
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1)) // a new press starts later than the refused one
    session.beginDesktopHold()
    val second = state.expansionRequest
    assertTrue("a second hold", second > first)
    assertAsksForTheMicrophone()
    session.open(EntryMode.Text)
    session.startDictation()
    assertTrue("dictation", state.expansionRequest > second)
    assertAsksForTheMicrophone()
  }

  @Test fun aTakuAudioThatCannotAskOpensItsAppInfo() {
    val settings = ComponentName("com.android.settings", "com.android.settings.AppInfo")
    shadowOf(app.packageManager).addActivityIfNotPresent(settings)
    shadowOf(app.packageManager).addIntentFilterForActivity(settings, IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
      addCategory(Intent.CATEGORY_DEFAULT)
      addDataScheme("package")
    })
    shadowOf(app).checkActivities(true)
    session.beginDesktopHold()
    val page = Robolectric.buildActivity(MicrophoneAccessActivity::class.java, MicrophoneAccessActivity.intent(app)).create().get()
    val opened = shadowOf(page).nextStartedActivity
    assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
    assertEquals(Uri.parse("package:$AUDIO"), opened.data)
    assertTrue(opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    assertTrue(page.isFinishing)
  }

  @Test fun aPhoneWithNeitherPageLeavesNoEmptyActivityBehind() {
    shadowOf(app).checkActivities(true)
    session.beginDesktopHold()
    val page = Robolectric.buildActivity(MicrophoneAccessActivity::class.java, MicrophoneAccessActivity.intent(app)).create().get()
    assertNull(shadowOf(page).nextStartedActivity)
    assertTrue(page.isFinishing)
  }

  @Test fun anAbsentTakuAudioIsNotAMissingPermission() {
    shadowOf(app.packageManager).deletePackage(AUDIO)
    shadowOf(app.packageManager).removeService(ComponentName(AUDIO, "$AUDIO.AudioEngineService"))
    assertFalse(MicrophoneAccess.missing(app))
  }

  private companion object { const val AUDIO = "org.agentos.audio" }
}
