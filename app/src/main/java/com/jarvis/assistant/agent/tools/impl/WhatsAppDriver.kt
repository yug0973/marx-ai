package com.jarvis.assistant.agent.tools.impl

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.assistant.agent.tools.ToolResult
import com.jarvis.assistant.service.JarvisAccessibilityService
import kotlinx.coroutines.delay

/**
 * WhatsApp has no public send API for personal accounts. The supported path is the
 * click-to-chat link, which opens the chat with the text pre-filled; the user (or, with
 * their Accessibility grant, Marx) presses Send. We then verify by looking for the
 * message bubble. View IDs below are WhatsApp's current ones and may change with updates,
 * so every step falls back to content descriptions and reports honestly when it can't verify.
 */
class WhatsAppDriver(private val context: Context) {

    fun installedPackage(): String? = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    suspend fun sendToNumber(e164: String, message: String, displayName: String): ToolResult {
        val pkg = installedPackage() ?: return ToolResult.failed("WhatsApp is not installed.")
        if (context.isLocked()) return ToolResult.failed("The phone is locked. Unlock it and ask again; WhatsApp can't be opened on the lock screen.")
        val digits = e164.filter { it.isDigit() }
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(message)}")
        context.startNewTask(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))

        val a11y = JarvisAccessibilityService.instance
            ?: return ToolResult.unverified("Opened $displayName's WhatsApp chat with the message typed in. Accessibility is off, so the user needs to tap Send.")
        if (!a11y.waitForPackage(pkg, 7000)) return ToolResult.unverified("Asked WhatsApp to open $displayName's chat but it didn't come to the front. The message was not confirmed as sent.")
        return pressSendAndVerify(a11y, pkg, message, displayName)
    }

    /** Group chats have no click-to-chat link; navigate WhatsApp's search UI instead. */
    suspend fun sendToChatByName(chatName: String, message: String): ToolResult {
        val pkg = installedPackage() ?: return ToolResult.failed("WhatsApp is not installed.")
        if (context.isLocked()) return ToolResult.failed("The phone is locked. Unlock it and ask again.")
        val a11y = JarvisAccessibilityService.instance
            ?: return ToolResult.failed("Sending to a WhatsApp group needs the Marx accessibility service. Turn it on in Permissions.")
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return ToolResult.failed("Can't open WhatsApp.")
        context.startNewTask(launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        if (!a11y.waitForPackage(pkg, 7000)) return ToolResult.failed("WhatsApp didn't open.")

        val search = a11y.waitForNode { it.viewIdResourceName == "$pkg:id/menuitem_search" || it.contentDescription?.toString().equals("Search", true) }
            ?: return ToolResult.failed("Couldn't find WhatsApp's search button. WhatsApp's layout may have changed.")
        a11y.click(search)
        val field = a11y.waitForNode { it.isEditable } ?: return ToolResult.failed("Couldn't find WhatsApp's search field.")
        a11y.setText(field, chatName)
        delay(900)
        val result = a11y.waitForNode(4000) { n ->
            (n.viewIdResourceName == "$pkg:id/conversations_row_contact_name" || n.className == "android.widget.TextView") &&
                n.text?.toString().equals(chatName, ignoreCase = true)
        } ?: return ToolResult.needsInput("No WhatsApp chat named \"$chatName\" was found. Ask the user for the exact chat name.")
        a11y.click(result)
        val entry = a11y.waitForNode { it.viewIdResourceName == "$pkg:id/entry" || (it.isEditable && it.className == "android.widget.EditText") }
            ?: return ToolResult.failed("Opened the chat but couldn't find the message box.")
        a11y.setText(entry, message)
        return pressSendAndVerify(a11y, pkg, message, chatName)
    }

    private suspend fun pressSendAndVerify(a11y: JarvisAccessibilityService, pkg: String, message: String, name: String): ToolResult {
        val send = a11y.waitForNode(5000) { isSendButton(it, pkg) }
            ?: return ToolResult.unverified("Opened $name's chat with the message ready, but couldn't find the Send button. The user should tap Send.")
        if (!a11y.click(send)) return ToolResult.unverified("Opened $name's chat but pressing Send failed. The user should tap Send.")
        // Verify: input box cleared and a bubble with our text is on screen.
        repeat(12) {
            delay(250)
            val root = a11y.root() ?: return@repeat
            val entry = a11y.find(root) { it.viewIdResourceName == "$pkg:id/entry" }
            val bubble = a11y.find(root) { n -> n.text?.toString()?.trim() == message.trim() && !n.isEditable }
            if (bubble != null && (entry == null || entry.text.isNullOrEmpty() || entry.text.toString() == entry.hintText?.toString())) {
                return ToolResult.verified("WhatsApp message sent to $name.")
            }
        }
        return ToolResult.unverified("Pressed Send in $name's chat, but couldn't confirm the message appeared. Ask the user to check WhatsApp.")
    }

    private fun isSendButton(n: AccessibilityNodeInfo, pkg: String) =
        n.viewIdResourceName == "$pkg:id/send" || n.contentDescription?.toString()?.equals("Send", ignoreCase = true) == true
}
