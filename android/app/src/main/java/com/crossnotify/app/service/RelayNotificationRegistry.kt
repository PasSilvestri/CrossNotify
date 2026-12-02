package com.crossnotify.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import com.crossnotify.app.crypto.NotificationActionMeta
import com.crossnotify.app.data.db.RelayNotificationMapDao
import com.crossnotify.app.data.db.RelayNotificationMapEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds live in-memory references to relayed [Notification.Action] objects (including their
 * non-serializable [PendingIntent]s and [RemoteInput]s), persists `notificationId -> sbnKey`
 * mappings to Room for process-restart recovery, and tracks recently executed replies so
 * silent post-reply notification re-posts can be detected and forwarded as silent updates.
 */
@Singleton
class RelayNotificationRegistry @Inject constructor(
    @ApplicationContext private val context: Context,
    private val relayNotificationMapDao: RelayNotificationMapDao
) {
    data class CachedRelayedNotification(
        val channelId: String,
        val notificationId: String,
        val sbnKey: String,
        val packageName: String,
        val actions: List<Notification.Action>,
        val createdAt: Long = System.currentTimeMillis()
    )

    data class PendingReplyEcho(
        val sbnKey: String,
        val packageName: String,
        val replyText: String,
        val executedAt: Long,
        val previousLastAudibleMillis: Long
    )

    sealed class ActionExecutionResult {
        data object Executed : ActionExecutionResult()
        data class Failed(val reason: String) : ActionExecutionResult()
    }

    companion object {
        private const val TAG = "RelayNotifRegistry"
        private const val MAX_ENTRY_AGE_MS = 24 * 60 * 60 * 1000L
        private const val CANCEL_AFTER_ACTION_DELAY_MS = 350L
        private const val REPLY_ECHO_WINDOW_MS = 15_000L
        private const val TIGHT_SILENT_ECHO_WINDOW_MS = 3_500L

        /**
         * Extracts forwardable notification actions (RemoteInput inline replies + background
         * Broadcast/Service actions) in a deterministic order shared between notification capture
         * and live action lookup.
         */
        fun extractForwardableActions(
            notification: Notification
        ): Pair<List<NotificationActionMeta>, List<Notification.Action>> {
            val sourceActions = notification.actions
                ?: return emptyList<NotificationActionMeta>() to emptyList()
            val metas = mutableListOf<NotificationActionMeta>()
            val raw = mutableListOf<Notification.Action>()

            for (action in sourceActions) {
                val pi = action.actionIntent ?: continue
                val actionTitle = action.title?.toString()?.trim().orEmpty()
                if (actionTitle.isBlank()) continue

                val remoteInputs = action.remoteInputs
                val hasRemoteInput = !remoteInputs.isNullOrEmpty()

                // On Android 12+ (API 31+), filter out pure Activity-launching actions that
                // Background Activity Launch (BAL) restrictions would block from background execution.
                if (!hasRemoteInput && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val isActivityIntent = runCatching { pi.isActivity }.getOrDefault(false)
                    if (isActivityIntent) continue
                }

                val firstRi = remoteInputs?.firstOrNull()
                val replyLabel = firstRi?.label?.toString()?.trim()?.takeIf { it.isNotBlank() }
                val choices = firstRi?.choices
                    ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotBlank() } }
                    ?.take(5)
                    .orEmpty()

                val idx = raw.size
                raw.add(action)
                metas.add(
                    NotificationActionMeta(
                        idx = idx,
                        title = actionTitle,
                        isReply = hasRemoteInput,
                        replyLabel = replyLabel,
                        choices = choices
                    )
                )
                if (raw.size >= 5) break
            }

            return metas to raw
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // notificationId -> CachedRelayedNotification
    private val byNotificationId = ConcurrentHashMap<String, CachedRelayedNotification>()

    // sbnKey -> set of (channelId, notificationId)
    private val bySbnKey = ConcurrentHashMap<String, MutableSet<Pair<String, String>>>()

    // sbnKey -> last known Ranking.lastAudiblyAlertedMillis (API 29+)
    private val lastAudibleTimeBySbnKey = ConcurrentHashMap<String, Long>()

    // sbnKey -> recently sent reply waiting for app's silent re-post echo
    private val pendingReplyEchoes = ConcurrentHashMap<String, PendingReplyEcho>()

    @Volatile
    private var cancelCallback: ((String) -> Unit)? = null

    @Volatile
    private var activeNotificationsCallback: (() -> Array<StatusBarNotification>?)? = null

    fun setCancelCallback(callback: ((String) -> Unit)?) {
        cancelCallback = callback
    }

    fun setActiveNotificationsCallback(callback: (() -> Array<StatusBarNotification>?)?) {
        activeNotificationsCallback = callback
    }

    fun recordAudibleTime(sbnKey: String, lastAudibleMillis: Long) {
        if (lastAudibleMillis > 0L) {
            lastAudibleTimeBySbnKey[sbnKey] = lastAudibleMillis
        }
    }

    suspend fun register(
        channelId: String,
        notificationId: String,
        sbnKey: String,
        packageName: String,
        actions: List<Notification.Action>
    ) {
        val now = System.currentTimeMillis()
        pruneStaleEntries(now)
        val entry = CachedRelayedNotification(
            channelId = channelId,
            notificationId = notificationId,
            sbnKey = sbnKey,
            packageName = packageName,
            actions = actions,
            createdAt = now
        )
        byNotificationId[notificationId] = entry
        val set = bySbnKey.computeIfAbsent(sbnKey) {
            Collections.newSetFromMap(ConcurrentHashMap())
        }
        set.add(channelId to notificationId)

        runCatching {
            relayNotificationMapDao.upsert(
                RelayNotificationMapEntity(
                    notificationId = notificationId,
                    channelId = channelId,
                    sbnKey = sbnKey,
                    createdAt = now
                )
            )
        }.onFailure { err ->
            Log.w(TAG, "Failed to persist relay notification map for $notificationId: ${err.message}")
        }
    }

    /**
     * Called when Android removes the original notification from the relay status bar.
     * Removes and returns all tracked `(channelId, notificationId)` pairs for [sbnKey],
     * including any persisted across process restarts.
     */
    suspend fun consumeBySbnKey(sbnKey: String): List<Pair<String, String>> {
        val combined = LinkedHashSet<Pair<String, String>>()

        bySbnKey.remove(sbnKey)?.forEach { pair ->
            byNotificationId.remove(pair.second)
            combined.add(pair)
        }
        lastAudibleTimeBySbnKey.remove(sbnKey)
        pendingReplyEchoes.remove(sbnKey)

        runCatching {
            val persisted = relayNotificationMapDao.getBySbnKey(sbnKey)
            for (row in persisted) {
                combined.add(row.channelId to row.notificationId)
                byNotificationId.remove(row.notificationId)
            }
            if (persisted.isNotEmpty()) {
                relayNotificationMapDao.deleteBySbnKey(sbnKey)
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to consume persisted relay map for $sbnKey: ${err.message}")
        }

        return combined.toList()
    }

    /**
     * Evaluates whether a newly posted notification for [sbnKey] is the target app's silent
     * post-reply re-post (echo) of a reply recently executed by CrossNotify.
     *
     * Uses multiple signals (EXTRA_REMOTE_INPUT_HISTORY, MessagingStyle self-sender / latest
     * message match, text match + silent flag/ranking, and tight silent-update window) so real
     * incoming messages from the other party are still delivered normally.
     */
    fun checkAndConsumeReplyEcho(
        sbnKey: String,
        notification: Notification,
        effectiveText: String,
        bigText: String,
        currentLastAudibleMillis: Long
    ): Boolean {
        val echo = pendingReplyEchoes[sbnKey] ?: return false
        val now = System.currentTimeMillis()
        val elapsedMs = now - echo.executedAt
        if (elapsedMs > REPLY_ECHO_WINDOW_MS) {
            pendingReplyEchoes.remove(sbnKey, echo)
            return false
        }

        val extras = notification.extras
        val normalizedReply = echo.replyText.trim()
        val onlyAlertOnce = (notification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0
        val silentByRanking = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && currentLastAudibleMillis > 0L) {
            currentLastAudibleMillis <= echo.previousLastAudibleMillis
        } else {
            onlyAlertOnce
        }
        val audiblyAlertedAgain = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            currentLastAudibleMillis > 0L &&
            currentLastAudibleMillis > echo.previousLastAudibleMillis

        // Signal 1: Standard Android RemoteInput history contains our reply
        val historyMatch = extras?.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY)
            ?.any { it?.toString()?.trim().equals(normalizedReply, ignoreCase = true) }
            ?: false

        // Signal 2: MessagingStyle EXTRA_MESSAGES latest message matches our reply or self sender
        val messagingMatch = matchesMessagingStyleSelfOrReply(extras, normalizedReply)

        // Signal 3: Notification text/bigText contains our reply AND did not audibly alert again
        val textContainsReply = normalizedReply.isNotEmpty() &&
            (effectiveText.contains(normalizedReply, ignoreCase = true) ||
                bigText.contains(normalizedReply, ignoreCase = true))
        val silentTextMatch = textContainsReply && (silentByRanking || onlyAlertOnce)

        // Signal 4: Tight post-reply window with silent update flag & no new audible alert
        val tightSilentMatch = elapsedMs <= TIGHT_SILENT_ECHO_WINDOW_MS &&
            silentByRanking && onlyAlertOnce && !audiblyAlertedAgain

        if (historyMatch || messagingMatch || silentTextMatch || tightSilentMatch) {
            pendingReplyEchoes.remove(sbnKey, echo)
            Log.i(
                TAG,
                "Detected silent post-reply echo for $sbnKey " +
                    "(history=$historyMatch, messaging=$messagingMatch, text=$silentTextMatch, tight=$tightSilentMatch)"
            )
            return true
        }

        // If the notification audibly alerted again and didn't match our reply, a real new
        // incoming message arrived — clear the pending echo so it doesn't interfere later.
        if (audiblyAlertedAgain) {
            pendingReplyEchoes.remove(sbnKey, echo)
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun matchesMessagingStyleSelfOrReply(extras: Bundle?, normalizedReply: String): Boolean {
        if (extras == null) return false
        val rawMessages = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return false
        val lastBundle = rawMessages.lastOrNull() as? Bundle ?: return false

        val lastText = lastBundle.getCharSequence("text")?.toString()?.trim().orEmpty()
        if (normalizedReply.isNotEmpty() && lastText.equals(normalizedReply, ignoreCase = true)) {
            return true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val selfPerson = extras.getParcelable<Person>(Notification.EXTRA_MESSAGING_PERSON)
            val senderPerson = lastBundle.getParcelable<Person>("sender_person")
            if (selfPerson != null && senderPerson != null) {
                val sameKey = !selfPerson.key.isNullOrBlank() && selfPerson.key == senderPerson.key
                val sameName = !selfPerson.name.isNullOrBlank() &&
                    selfPerson.name.toString().equals(senderPerson.name?.toString(), ignoreCase = true)
                if (sameKey || sameName) return true
            }
        } else {
            val selfDisplayName = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)?.toString()?.trim()
            val senderName = lastBundle.getCharSequence("sender")?.toString()?.trim()
            if (!selfDisplayName.isNullOrBlank() && selfDisplayName.equals(senderName, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    /**
     * Executes a relayed [Notification.Action] on the relay device on behalf of a subscriber:
     * - Recovers `sbnKey` from Room if the in-memory cache was cleared by a process restart.
     * - Prefers the live [StatusBarNotification]'s freshest [PendingIntent] over stale cached ones.
     * - For inline replies: tracks a [PendingReplyEcho] and keeps the notification on the relay
     *   device (Option B) so the app's silent re-post updates subscribers cleanly.
     * - For non-reply actions (e.g. "Mark as read"): cancels the relay notification after a short delay.
     */
    suspend fun executeAction(
        notificationId: String,
        actionIndex: Int,
        replyText: String?
    ): ActionExecutionResult {
        val cachedEntry = byNotificationId[notificationId]
        val persistedRow = if (cachedEntry == null) {
            runCatching { relayNotificationMapDao.getById(notificationId) }.getOrNull()
        } else {
            null
        }

        val sbnKey = cachedEntry?.sbnKey ?: persistedRow?.sbnKey
            ?: return ActionExecutionResult.Failed("Notification is no longer active on relay device")

        val liveSbn = runCatching {
            activeNotificationsCallback?.invoke()?.firstOrNull { it.key == sbnKey }
        }.getOrNull()

        val liveActions = liveSbn?.notification?.let { extractForwardableActions(it).second }
        val actions = if (!liveActions.isNullOrEmpty()) liveActions else cachedEntry?.actions.orEmpty()
        val action = actions.getOrNull(actionIndex)
            ?: return ActionExecutionResult.Failed("Action index $actionIndex is not available")

        val pendingIntent = action.actionIntent
            ?: return ActionExecutionResult.Failed("Action has no PendingIntent")

        val packageName = liveSbn?.packageName ?: cachedEntry?.packageName.orEmpty()
        val remoteInputs = action.remoteInputs
        val isReplyAction = !remoteInputs.isNullOrEmpty() && replyText != null

        return try {
            if (isReplyAction) {
                val fillInIntent = Intent()
                val resultsBundle = Bundle()
                for (ri in remoteInputs!!) {
                    resultsBundle.putCharSequence(ri.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(remoteInputs, fillInIntent, resultsBundle)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    RemoteInput.setResultsSource(fillInIntent, RemoteInput.SOURCE_FREE_FORM_INPUT)
                }

                // Register pending reply echo BEFORE sending so even an immediate app re-post is caught
                pendingReplyEchoes[sbnKey] = PendingReplyEcho(
                    sbnKey = sbnKey,
                    packageName = packageName,
                    replyText = replyText!!,
                    executedAt = System.currentTimeMillis(),
                    previousLastAudibleMillis = lastAudibleTimeBySbnKey[sbnKey] ?: 0L
                )

                pendingIntent.send(context, 0, fillInIntent)

                // Option B: Keep the notification alive on the relay phone so the app's updated
                // thread remains visible there; only drop the executed notificationId from tracking.
                removeSingleNotificationTracking(sbnKey, notificationId)
            } else {
                pendingIntent.send()

                // Drop only the executed notificationId so any older peer IDs for the same sbnKey
                // are still dismissed if onNotificationRemoved fires when the notification clears.
                removeSingleNotificationTracking(sbnKey, notificationId)

                val cancelFn = cancelCallback
                if (cancelFn != null) {
                    scope.launch {
                        delay(CANCEL_AFTER_ACTION_DELAY_MS)
                        runCatching { cancelFn(sbnKey) }
                            .onFailure { err ->
                                Log.w(TAG, "Failed to cancel relay notification $sbnKey: ${err.message}")
                            }
                    }
                }
            }

            ActionExecutionResult.Executed
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "PendingIntent was canceled for notification $notificationId: ${e.message}")
            pendingReplyEchoes.remove(sbnKey)
            removeSingleNotificationTracking(sbnKey, notificationId)
            ActionExecutionResult.Failed("Notification action expired on relay device")
        } catch (e: Exception) {
            Log.e(TAG, "Error executing action $actionIndex for notification $notificationId", e)
            pendingReplyEchoes.remove(sbnKey)
            ActionExecutionResult.Failed(e.message ?: "Failed to execute action")
        }
    }

    private suspend fun removeSingleNotificationTracking(sbnKey: String, notificationId: String) {
        val removed = byNotificationId.remove(notificationId)
        val set = bySbnKey[sbnKey]
        if (set != null) {
            if (removed != null) {
                set.remove(removed.channelId to notificationId)
            } else {
                set.removeIf { it.second == notificationId }
            }
            if (set.isEmpty()) {
                bySbnKey.remove(sbnKey, set)
            }
        }
        runCatching { relayNotificationMapDao.deleteById(notificationId) }
    }

    private suspend fun pruneStaleEntries(now: Long) {
        val cutoff = now - MAX_ENTRY_AGE_MS
        val iterator = byNotificationId.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.createdAt < cutoff) {
                iterator.remove()
                bySbnKey[entry.value.sbnKey]?.remove(entry.value.channelId to entry.key)
            }
        }
        val keyIterator = bySbnKey.entries.iterator()
        while (keyIterator.hasNext()) {
            if (keyIterator.next().value.isEmpty()) {
                keyIterator.remove()
            }
        }
        val echoCutoff = now - REPLY_ECHO_WINDOW_MS * 2
        val echoIterator = pendingReplyEchoes.entries.iterator()
        while (echoIterator.hasNext()) {
            if (echoIterator.next().value.executedAt < echoCutoff) {
                echoIterator.remove()
            }
        }
        runCatching { relayNotificationMapDao.pruneOlderThan(cutoff) }
    }
}
