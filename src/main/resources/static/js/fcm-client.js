/* ==========================================================================
   WRMS FIREBASE CLOUD MESSAGING (FCM) WEB PUSH CLIENT MODULE
   Provides clean, non-intrusive Web Push registration and notifications.
   ========================================================================== */

(function (window) {
  'use strict';

  const WrmsFcm = {
    config: null,
    messaging: null,
    swRegistration: null,
    currentToken: null,
    initialized: false,

    isBrowserNotificationSupported() {
      return 'Notification' in window;
    },

    isFcmSupported() {
      return (
        'serviceWorker' in navigator &&
        'PushManager' in window &&
        'Notification' in window &&
        typeof window.firebase !== 'undefined'
      );
    },

    isSupported() {
      return this.isBrowserNotificationSupported() || this.isFcmSupported();
    },

    isLocalBrowserEnabled() {
      return (
        this.isBrowserNotificationSupported() &&
        Notification.permission === 'granted' &&
        localStorage.getItem('wrms_browser_notif_enabled') !== 'false'
      );
    },

    showBrowserNotificationIfAllowed(notif) {
      if (!notif || !this.isLocalBrowserEnabled()) return false;
      const dedupeId = notif.id != null ? String(notif.id) : (notif.title || 'msg');
      const dedupeKey = 'wrms_notif_popped_' + dedupeId;
      try {
        const last = Number(localStorage.getItem(dedupeKey) || '0');
        if (last && Date.now() - last < 10 * 60 * 1000) {
          return false;
        }
        localStorage.setItem(dedupeKey, String(Date.now()));
      } catch (_) {}
      try {
        const title = notif.title || 'WRMS Notification';
        const body = notif.message || notif.body || '';
        const n = new Notification(title, {
          body: body,
          icon: '/favicon.ico',
          tag: 'wrms-notif-' + dedupeId
        });
        n.onclick = () => {
          try { window.focus(); } catch (_) {}
          try { n.close(); } catch (_) {}
        };
        return true;
      } catch (e) {
        console.warn('[WRMS NOTIF] Browser Notification API display skipped:', e.message);
        return false;
      }
    },

    getPermissionState() {
      if (!('Notification' in window)) return 'unsupported';
      return Notification.permission; // 'granted', 'denied', or 'default'
    },

    detectDeviceType() {
      const ua = navigator.userAgent || '';
      let os = 'Unknown OS';
      if (ua.includes('Win')) os = 'Windows';
      else if (ua.includes('Mac')) os = 'macOS';
      else if (ua.includes('Linux')) os = 'Linux';
      else if (ua.includes('Android')) os = 'Android';
      else if (ua.includes('iPhone') || ua.includes('iPad')) os = 'iOS';

      let browser = 'Browser';
      if (ua.includes('Chrome') && !ua.includes('Edg')) browser = 'Chrome';
      else if (ua.includes('Edg')) browser = 'Edge';
      else if (ua.includes('Firefox')) browser = 'Firefox';
      else if (ua.includes('Safari') && !ua.includes('Chrome')) browser = 'Safari';

      return `${browser} on ${os}`;
    },

    async fetchConfig() {
      if (this.config) return this.config;
      try {
        const token = sessionStorage.getItem('wrmsToken');
        const headers = { Accept: 'application/json' };
        if (token) headers['Authorization'] = `Bearer ${token}`;

        const res = await fetch('/api/notifications/fcm/config', { headers });
        if (!res.ok) return null;
        this.config = await res.json();
        return this.config;
      } catch (e) {
        console.warn('[WRMS FCM] Failed to fetch FCM config from backend:', e.message);
        return null;
      }
    },

    async init() {
      if (this.initialized) return;
      if (!this.isFcmSupported()) {
        console.info('[WRMS NOTIF] Running in built-in In-App SSE + Browser Notification mode.');
        return;
      }

      const cfg = await this.fetchConfig();
      if (!cfg || !cfg.enabled || !cfg.configured) {
        console.info('[WRMS NOTIF] Optional external FCM disabled on server; using built-in In-App SSE + Browser Notifications.');
        return;
      }

      try {
        if (window.firebase.apps.length === 0) {
          window.firebase.initializeApp({
            apiKey: cfg.apiKey,
            projectId: cfg.projectId,
            messagingSenderId: cfg.messagingSenderId,
            appId: cfg.appId
          });
        }

        this.messaging = window.firebase.messaging();

        // Register the background service worker with search params for initialization
        const swQuery = `?apiKey=${encodeURIComponent(cfg.apiKey)}&projectId=${encodeURIComponent(cfg.projectId)}&messagingSenderId=${encodeURIComponent(cfg.messagingSenderId)}&appId=${encodeURIComponent(cfg.appId)}`;
        this.swRegistration = await navigator.serviceWorker.register('/firebase-messaging-sw.js' + swQuery);

        // Notify service worker of config in case it is already running
        if (this.swRegistration.active) {
          this.swRegistration.active.postMessage({
            type: 'WRMS_FCM_CONFIG',
            config: {
              apiKey: cfg.apiKey,
              projectId: cfg.projectId,
              messagingSenderId: cfg.messagingSenderId,
              appId: cfg.appId
            }
          });
        }

        // Handle foreground notifications seamlessly
        this.messaging.onMessage((payload) => {
          console.info('[WRMS FCM] Foreground message received:', payload);
          const title = payload.notification?.title || payload.data?.title || 'WRMS Notification';
          const body = payload.notification?.body || payload.data?.body || '';

          // Show in-app toast if toast function exists
          if (typeof window.toast === 'function') {
            window.toast(`🔔 ${title}: ${body}`, 'info');
          }

          // Trigger in-app notification refresh
          if (typeof window.fetchNotifications === 'function') {
            window.fetchNotifications().catch(() => {});
          }
        });

        this.initialized = true;
        console.info('[WRMS FCM] Firebase Cloud Messaging client initialized successfully.');

        // If permission was already granted in a previous session, silently register/refresh token
        if (Notification.permission === 'granted') {
          await this.retrieveAndRegisterToken(false);
        }
      } catch (err) {
        console.warn('[WRMS FCM] Error during FCM client initialization:', err);
      }
    },

    async requestPermissionAndRegister() {
      const cfg = await this.fetchConfig().catch(() => null);
      const fcmReady = !!(cfg && cfg.enabled && cfg.configured && this.isFcmSupported());

      let perm = this.getPermissionState();
      if (perm === 'unsupported') {
        localStorage.setItem('wrms_browser_notif_enabled', 'false');
        return {
          mode: 'IN_APP_SSE_ONLY',
          permission: 'unsupported',
          browserNotifications: false,
          fcmConfigured: fcmReady,
          fcmRegistered: false,
          message: 'Browser desktop notifications are unsupported here; built-in in-app real-time notifications are active.'
        };
      }

      if (perm === 'default') {
        try {
          perm = await Notification.requestPermission();
        } catch (err) {
          console.warn('[WRMS NOTIF] Permission prompt failed:', err);
          perm = this.getPermissionState();
        }
      }

      if (perm !== 'granted') {
        localStorage.setItem('wrms_browser_notif_enabled', 'false');
        return {
          mode: 'IN_APP_SSE_ONLY',
          permission: perm,
          browserNotifications: false,
          fcmConfigured: fcmReady,
          fcmRegistered: false,
          message: 'Browser notification permission is ' + perm + '. Built-in in-app real-time notifications remain active.'
        };
      }

      localStorage.setItem('wrms_browser_notif_enabled', 'true');

      if (fcmReady) {
        try {
          if (!this.initialized) {
            await this.init();
          }
          const token = await this.retrieveAndRegisterToken(true);
          return {
            mode: 'FCM_AND_BROWSER',
            permission: 'granted',
            browserNotifications: true,
            fcmConfigured: true,
            fcmRegistered: !!token,
            token: token,
            message: 'Browser notifications and Web Push enabled successfully!'
          };
        } catch (fcmErr) {
          console.warn('[WRMS FCM] External push token registration skipped, keeping Browser + In-App SSE active:', fcmErr.message);
        }
      }

      return {
        mode: 'IN_APP_SSE_AND_BROWSER',
        permission: 'granted',
        browserNotifications: true,
        fcmConfigured: fcmReady,
        fcmRegistered: false,
        message: 'Notifications enabled (In-App Real-Time + Browser Alerts active).'
      };
    },

    async retrieveAndRegisterToken(isUserInitiated = false) {
      if (!this.messaging || !this.config || !this.config.vapidKey) {
        throw new Error('FCM messaging or VAPID key is unavailable.');
      }

      try {
        const token = await this.messaging.getToken({
          vapidKey: this.config.vapidKey,
          serviceWorkerRegistration: this.swRegistration
        });

        if (!token) {
          throw new Error('No registration token returned from Firebase.');
        }

        this.currentToken = token;

        // Register token with WRMS backend
        const authToken = sessionStorage.getItem('wrmsToken');
        if (!authToken) {
          console.warn('[WRMS FCM] User not logged in; skipping backend token registration.');
          return token;
        }

        const res = await fetch('/api/notifications/fcm/register-token', {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            Accept: 'application/json',
            Authorization: `Bearer ${authToken}`
          },
          body: JSON.stringify({
            token: token,
            deviceType: this.detectDeviceType()
          })
        });

        const data = await res.json().catch(() => ({}));
        if (!res.ok || !data.success) {
          throw new Error(data.message || 'Failed to register token with server.');
        }

        localStorage.setItem('wrms_fcm_token_registered', 'true');
        console.info('[WRMS FCM] Device successfully registered for push notifications.');
        return token;
      } catch (err) {
        console.error('[WRMS FCM] Failed to retrieve or register FCM token:', err);
        throw err;
      }
    },

    async unregister() {
      if (this.messaging && this.currentToken) {
        try {
          await this.messaging.deleteToken();
        } catch (e) {
          console.warn('[WRMS FCM] deleteToken warning:', e);
        }
      }

      const authToken = sessionStorage.getItem('wrmsToken');
      if (authToken && this.currentToken) {
        try {
          await fetch('/api/notifications/fcm/unregister-token', {
            method: 'POST',
            headers: {
              'Content-Type': 'application/json',
              Authorization: `Bearer ${authToken}`
            },
            body: JSON.stringify({ token: this.currentToken })
          });
        } catch (e) {
          console.warn('[WRMS FCM] unregister endpoint warning:', e);
        }
      }

      this.currentToken = null;
      localStorage.removeItem('wrms_fcm_token_registered');
      localStorage.setItem('wrms_browser_notif_enabled', 'false');
    },

    async getStatus() {
      const supported = this.isSupported();
      const permission = this.getPermissionState();
      const localEnabled = this.isLocalBrowserEnabled();
      let registered = localEnabled;
      let activeDeviceCount = 0;
      let pushConfigured = false;
      let mode = localEnabled ? 'IN_APP_SSE_AND_BROWSER' : 'IN_APP_SSE_ONLY';

      const authToken = sessionStorage.getItem('wrmsToken');
      if (authToken) {
        try {
          const res = await fetch('/api/notifications/fcm/status', {
            headers: { Authorization: `Bearer ${authToken}` }
          });
          if (res.ok) {
            const data = await res.json();
            registered = localEnabled || data.registered || false;
            activeDeviceCount = data.activeDeviceCount || 0;
            pushConfigured = data.pushConfigured || false;
            if (pushConfigured && data.registered) {
              mode = 'FCM_AND_IN_APP';
            }
          }
        } catch (ignored) {}
      }

      return {
        supported,
        permission,
        registered,
        localEnabled,
        activeDeviceCount,
        pushConfigured,
        inAppSseEnabled: true,
        mode
      };
    },

    async getDetailedDiagnostics() {
      const isHttps = window.location.protocol === 'https:' || window.location.hostname === 'localhost' || window.location.hostname === '127.0.0.1';
      const supported = this.isSupported();
      const permission = this.getPermissionState();
      const swState = this.swRegistration ? 'REGISTERED' : (navigator.serviceWorker ? 'UNREGISTERED' : 'UNSUPPORTED');
      const fcmInit = this.initialized && !!this.messaging;
      const tokenPresent = !!this.currentToken;
      const backendRegistered = localStorage.getItem('wrms_fcm_token_registered') === 'true';

      let serverDiag = {};
      const authToken = sessionStorage.getItem('wrmsToken');
      if (authToken) {
        try {
          const res = await fetch('/api/notifications/fcm/diagnostics', {
            headers: { Authorization: `Bearer ${authToken}` }
          });
          if (res.ok) serverDiag = await res.json();
        } catch (_) {}
      }

      return {
        https: isHttps,
        browserSupported: supported,
        permission: permission.toUpperCase(),
        serviceWorker: swState,
        fcmInitialized: fcmInit,
        tokenPresent: tokenPresent,
        backendRegistered: backendRegistered,
        deviceType: this.detectDeviceType(),
        serverConfigured: serverDiag.serverConfigured || false,
        webConfigured: serverDiag.webConfigured || (this.config && this.config.configured) || false,
        activeDeviceCount: serverDiag.userActiveDevices || 0,
        mode: serverDiag.mode || 'UNKNOWN'
      };
    }
  };

  window.WrmsFcm = WrmsFcm;
})(window);
