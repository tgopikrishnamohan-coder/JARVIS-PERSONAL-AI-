package com.personal.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        private const val PKG_WHATSAPP = "com.whatsapp"
        private const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"

        @Volatile
        var pendingAutoSend = false

        private val handler = Handler(Looper.getMainLooper())
        private var timeoutRunnable: Runnable? = null

        fun sendWhatsAppMessage(context: Context, phoneWithCountryCode: String, message: String) {
            val cleanPhone = phoneWithCountryCode.replace("+", "").replace(" ", "")
            val url = "https://api.whatsapp.com/send?phone=$cleanPhone&text=${Uri.encode(message)}"

            pendingAutoSend = true
            timeoutRunnable?.let { handler.removeCallbacks(it) }
            timeoutRunnable = Runnable { pendingAutoSend = false }
            handler.postDelayed(timeoutRunnable!!, 10_000L) // Safety 10s expiry

            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                resolveWhatsAppPackage(context)?.let { setPackage(it) }
            }
            context.startActivity(intent)
        }

        private fun resolveWhatsAppPackage(context: Context): String? {
            val pm = context.packageManager
            return when {
                pm.getLaunchIntentForPackage(PKG_WHATSAPP) != null -> PKG_WHATSAPP
                pm.getLaunchIntentForPackage(PKG_WHATSAPP_BUSINESS) != null -> PKG_WHATSAPP_BUSINESS
                else -> null
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!pendingAutoSend) return
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != PKG_WHATSAPP && pkg != PKG_WHATSAPP_BUSINESS) return

        val root = rootInActiveWindow ?: return
        val sendBtn = findWhatsAppSendButton(root, pkg) ?: return

        if (sendBtn.isEnabled && sendBtn.isClickable) {
            pendingAutoSend = false
            timeoutRunnable?.let { handler.removeCallbacks(it) }
            sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)

            // Return user back to their previous app/tab automatically
            handler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_BACK)
                handler.postDelayed({
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }, 350L)
            }, 600L)
        }
    }

    private fun findWhatsAppSendButton(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        // Layer 1: Standard WhatsApp / WhatsApp Business resource ID
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        if (byId.isNotEmpty()) {
            val btn = byId.first()
            if (btn.isEnabled && btn.isClickable) return btn
        }

        // Layer 2: Accessibility Content Description fallback
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString()?.lowercase()?.trim()
            if ((desc == "send" || desc == "send message") && node.isEnabled && node.isClickable) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    override fun onInterrupt() {
        pendingAutoSend = false
    }
}
