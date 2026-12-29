package expo.modules.standaloneruntime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTalkTest {
  private val said = "I opened the display settings for you. Dark mode is on now."

  @Test fun itsOwnVoiceIsNotTheUser() {
    assertNull(LiveTalk.withoutEcho("opened the display settings", said))
    assertNull("misheard a little", LiveTalk.withoutEcho("i opened a display settings for you", said))
    assertNull(LiveTalk.withoutEcho("  ", said))
    assertEquals("no go back to wifi", LiveTalk.withoutEcho("no go back to wifi", said))
    assertEquals("cutting in halfway", "please turn it off again", LiveTalk.withoutEcho("i opened the display settings please turn it off again", said))
    assertEquals("nothing was said yet", "display settings", LiveTalk.withoutEcho("display settings", ""))
    assertEquals("stop always counts", "stop", LiveTalk.withoutEcho("stop", "Tap Stop to end."))
  }

  @Test fun oneStrayWordDoesNotInterrupt() {
    assertFalse(LiveTalk.interrupts("hm"))
    assertTrue(LiveTalk.interrupts("Stop!"))
    assertTrue(LiveTalk.interrupts("open wifi"))
    assertTrue(LiveTalk.interrupts("打开设置"))
  }

  @Test fun stopIsAWordOfItsOwn() {
    assertTrue(LiveTalk.isStop("Stop."))
    assertFalse(LiveTalk.isStop("stop the music"))
    assertTrue(LiveTalk.isMicOff("Stop listening"))
    assertFalse(LiveTalk.isStop("Stop listening"))
  }

  @Test fun onlyATapAllowsPaying() {
    val pay = listOf("Allow", "Don't")
    for (yes in listOf("allow", "yes", "Allow it")) assertNull(yes, LiveTalk.answer(yes, pay))
    assertEquals("Don't", LiveTalk.answer("no", pay))
    assertEquals("Don't", LiveTalk.answer("Don't.", pay))
    assertEquals("Yes", LiveTalk.answer("yes", listOf("Yes", "No")))
    assertNull(LiveTalk.answer("maybe", listOf("Yes", "No")))
  }

  @Test fun anAnswerIsSaidWhileItIsWritten() {
    val s = LiveTalk.Sentences()
    assertEquals("", s.take("Opening Set", false))
    assertEquals("Opening Settings.", s.take("Opening Settings. Then I", false))
    assertEquals("", s.take("Opening Settings. Then I", false))
    assertEquals("Then I scroll.", s.take("Opening Settings. Then I scroll.", true))
    assertEquals("not twice", "", s.take("Opening Settings. Then I scroll.", true))
    assertEquals("the next step is a new text", "Done.", s.take("Done.", true))
  }

  @Test fun codeAndEssaysAreNotReadOut() {
    val s = LiveTalk.Sentences()
    assertEquals("Run this:", s.take("Run this:\n", false))
    assertEquals("", s.take("Run this:\n```\nls. \n", false))
    assertEquals("It lists files.", s.take("Run this:\n```\nls. \n```\nIt lists files.", true))
    s.reset()
    var text = ""; var spoken = 0
    repeat(100) { text += "This is one more sentence. "; spoken += s.take(text, false).length }
    assertTrue("$spoken", spoken in 800..1000)
  }
}
