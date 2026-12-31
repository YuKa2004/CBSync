package com.cbsync.app.service

import android.service.notification.NotificationListenerService

/**
 * Session 3 permission anchor only.
 *
 * MediaSessionManager.getActiveSessions() requires a ComponentName belonging to an enabled
 * NotificationListenerService. This class intentionally does not implement any notification
 * handling; the Notifications module arrives in Session 4 and can extend/replace this service.
 */
class MediaSessionAccessService : NotificationListenerService()
