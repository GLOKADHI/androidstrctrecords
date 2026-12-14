# Firebase notifications

This implementation extends StrictRecords' existing Firebase Auth and Firestore account. Android and Windows submit compact event envelopes to Firestore; Cloud Functions route them through preferences and an idempotent outbox. The Windows client imports recent cloud events into its authenticated notification history. It does not create a second database.

## Status and delivery guarantees

- The source code, Firestore rules/indexes, Android FCM receiver, Windows settings/history bridge, and focused tests are in this repository.
- No Cloud Function was deployed and no real email, SMS, or push message was sent as part of this change. Provider credentials, contact verification, device registration, and a real destination are required before those channels can be considered live.
- FCM `PROVIDER_ACCEPTED` means Firebase accepted a send request. Android `APP_POSTED` means the app's notification manager accepted the notification. `READ` means the app recorded an open. None of these states proves that a person saw the notification.
- SMTP acceptance is not recipient delivery. SMS can reach `DELIVERED` only if the configured gateway calls the authenticated status webhook.
- Firestore triggers are at-least-once. Event IDs and outbox IDs are deterministic and delivery uses a processing lease, retry backoff, and provider idempotency key where supported. SMTP cannot guarantee exactly-once delivery if a process stops after the SMTP server accepted a message but before Firestore records that acceptance; use an email API with idempotency if that guarantee is required.
- The browser-based iOS timer has no native FCM registration. iOS push requires a native app and APNs setup; iOS timer presence is not represented as an iOS push device.

## Firebase services

The project already has Firebase Authentication and Cloud Firestore configuration. This feature adds:

1. Cloud Functions for Firebase (2nd generation, Node.js 22) for routing, delivery, retries, daily summaries, heartbeat monitoring, verification, and provider webhooks.
2. Cloud Scheduler for periodic retry, daily summary, cleanup, and heartbeat tasks.
3. Firebase Cloud Messaging for Android push.
4. Google Secret Manager for SMTP and SMS provider configuration.
5. Firestore indexes for retry queries and registered Android devices.

Cloud Functions deployment requires the Firebase Blaze billing plan; function, scheduler, logging, and network usage can incur charges. FCM itself is listed as a no-cost Firebase product, but project usage and other services still need review. No billing state or budget was inspected or changed.

## Collections

Under `workspaces/{workspaceId}`:

- `notification_preferences/current`: channel, category, quiet-hours, and daily digest settings.
- `notification_contacts/current`: email/phone and verification/consent status.
- `notification_devices/{deviceId}`: Android installation token and state.
- `notification_events/{eventId}`: compact source, event, verification and synchronization envelope.
- `notification_outbox/{eventId_channel}`: one delivery attempt stream per event and channel.
- `notification_delivery_logs/{eventId_channel}`: provider acceptance, app-posted/read state, retries, and provider status.
- Existing `daily_point_summaries/{date}`: authoritative finalized points figures used by the daily notification.

The Functions-only `notification_verification_challenges` and `notification_provider_webhook_events` collections hold short-lived challenges and webhook deduplication records. Rules deny clients direct writes to contacts, outbox, and delivery logs. Settings and contact changes pass through authenticated callables that verify workspace ownership.

## Configure providers

Do not put secret values in source code, APK assets, desktop settings, or this document. Set them with Firebase Secret Manager using Firebase CLI prompts. SMTP secrets are:

- `STRICTRECORDS_SMTP_HOST`
- `STRICTRECORDS_SMTP_PORT`
- `STRICTRECORDS_SMTP_USERNAME`
- `STRICTRECORDS_SMTP_PASSWORD`
- `STRICTRECORDS_EMAIL_FROM`

SMS secrets are:

- `STRICTRECORDS_SMS_GATEWAY_URL` (HTTPS endpoint implementing the adapter contract below)
- `STRICTRECORDS_SMS_GATEWAY_TOKEN`
- `STRICTRECORDS_SMS_SENDER_ID`
- `STRICTRECORDS_SMS_DLT_TEMPLATE_ID`
- `STRICTRECORDS_SMS_OTP_TEMPLATE_ID`
- `STRICTRECORDS_SMS_WEBHOOK_SECRET`

The SMS adapter sends JSON with `to`, `from`, `template_id`, `message`, and `idempotency_key`, authenticates with `Authorization: Bearer …`, and uses a 15-second timeout. A successful 2xx response means accepted, not delivered; return an `x-message-id` header if available. The provider should honor `Idempotency-Key`. Configure its delivery-status and inbound STOP callbacks to the deployed `smsProviderWebhook` URL, with `x-strictrecords-webhook-token` set to the webhook secret. The SMS body is intentionally fixed so it can be registered as a provider template; the OTP is sent using the separate OTP template and a `code` variable.

For Indian SMS, use an operator/provider that supports applicable TRAI DLT entity registration, sender/header and content-template registration, and required consent/preferences. TRAI's current sender guidance lists Principal Entity registration, header assignment, content-template registration and applicable consent steps ([TRAI Advice to Senders](https://trai.gov.in/advice-to-senders)). Register the exact fixed alert text and OTP content with the provider and verify its current DLT workflow before enabling SMS. The implementation keeps SMS off by default and requires a verified E.164 phone plus explicit opt-in. STOP/unsubscribe callbacks disable SMS for the matching contact.

Email and SMS preferences are off by default. Email requires a verified address; SMS requires a verified phone and explicit consent. Push defaults on but requires an Android token. Critical alerts only bypass quiet hours when the user explicitly enables that option.

## Local validation and deployment

From the repository root:

```powershell
Set-Location functions
npm test
Set-Location ..
python -m pytest tests/test_firebase_notification_sync.py
```

Emulator Suite command:

```powershell
firebase emulators:start --only auth,firestore,functions
```

After reviewing billing, provider configuration, verified test contacts, and emulator results, deploy explicitly:

```powershell
firebase deploy --only functions,firestore:rules,firestore:indexes
```

The Firebase project is selected from the existing `.firebaserc`; inspect `firebase use` before any deploy. This document does not authorize deployment or real message delivery.

## Known limits before production use

- No deployed Functions, SMTP/SMS secrets, SMS gateway, verified recipient, or real delivery receipt has been configured in this workspace.
- Android app-posted/read receipts require a signed-in device with notification permission. Android may suppress notifications at OS level; the server cannot prove visibility.
- Windows cloud event import populates the existing notification center; a Windows toast is only available where the existing app notification infrastructure supports it.
- A daily report waits for a finalized ledger summary and uses that authoritative snapshot; it does not reconstruct transactions in Cloud Functions.
- The daily digest currently uses the latest ledger summary timezone to identify the ledger date. Align that timezone with the selected digest timezone when configuring a non-default timezone.
- Provider webhook payload formats vary; map the provider's delivery and STOP events to the documented generic fields before enabling the endpoint.
- Exercise the full emulator and real-device test matrix with test destinations before production. No real-device push delivery was tested in this change.
