import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import request from 'supertest';
import {
  createTestContext,
  VALID_TEST_SERVICE_ACCOUNT,
  VALID_TEST_CLIENT_CONFIG,
} from './helpers/testApp.js';

describe('Subscriber Key Engine & Individual Revocation (Test 9)', () => {
  let testEnv: Awaited<ReturnType<typeof createTestContext>>;
  let authCookie: string;
  let relayKey: string;
  let channelId: string;

  beforeEach(async () => {
    testEnv = await createTestContext({
      crossnotifySetupToken: 'test-token',
    });

    // 1. Setup admin
    const setupRes = await request(testEnv.ctx.app)
      .post('/admin/api/setup/admin')
      .send({
        setupToken: 'test-token',
        username: 'admin',
        password: 'password123456!',
      });
    authCookie = setupRes.headers['set-cookie'][0];

    // 2. Set public url
    testEnv.ctx.services.settingsService.set('public_url', 'http://127.0.0.1:3000');

    // 3. Upload Firebase config
    await request(testEnv.ctx.app)
      .post('/admin/api/firebase/service-account')
      .set('Cookie', authCookie)
      .send(VALID_TEST_SERVICE_ACCOUNT);
    await request(testEnv.ctx.app)
      .post('/admin/api/firebase/client-config')
      .set('Cookie', authCookie)
      .send(VALID_TEST_CLIENT_CONFIG);

    // 4. Create and activate relay
    const relayRes = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Work Relay' });
    channelId = relayRes.body.channelId;
    relayKey = relayRes.body.qrPayload.apiKey;

    await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${relayKey}`)
      .send({ deviceName: 'Pixel 8' });
  });

  afterEach(() => {
    testEnv.cleanup();
  });

  it('relay mints unique subscriber key and subscriber initializes successfully', async () => {
    // 1. Relay mints key
    const mintRes = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`);

    expect(mintRes.status).toBe(201);
    expect(mintRes.body.subscriberId).toBeDefined();
    expect(mintRes.body.apiKey.startsWith('cns_')).toBe(true);
    expect(mintRes.body.expiresAt).toBeGreaterThan(Date.now());

    const subKey = mintRes.body.apiKey;
    const subId = mintRes.body.subscriberId;

    // 2. Subscriber initializes
    const initRes = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({
        fcmToken: 'fcm_token_subscriber_1',
        deviceName: 'Galaxy Tab S9',
        deviceModel: 'SM-X810',
        deliveryMode: 'battery_saver',
      });

    expect(initRes.status).toBe(200);
    expect(initRes.body.subscriberId).toBe(subId);
    expect(initRes.body.channelId).toBe(channelId);
    expect(initRes.body.deliveryMode).toBe('battery_saver');

    // Appears on dashboard channel detail
    const detailRes = await request(testEnv.ctx.app)
      .get(`/admin/api/channels/${channelId}`)
      .set('Cookie', authCookie);

    expect(detailRes.status).toBe(200);
    expect(detailRes.body.subscriberCount).toBe(1);
    expect(detailRes.body.subscribers.length).toBe(1);
    expect(detailRes.body.subscribers[0].subscriberId).toBe(subId);
    expect(detailRes.body.subscribers[0].deviceName).toBe('Galaxy Tab S9');
    // Does NOT leak FCM token or API key in admin response
    expect(detailRes.body.subscribers[0].fcm_token).toBeUndefined();
    expect(detailRes.body.subscribers[0].api_key_hash).toBeUndefined();
  });

  it('subscriber self-update is idempotent and token update does not duplicate rows', async () => {
    const mintRes = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`);
    const subKey = mintRes.body.apiKey;

    await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({
        fcmToken: 'token_v1',
        deviceName: 'Tab',
      });

    // Update token & delivery mode via /subscribers/self
    const updateRes = await request(testEnv.ctx.app)
      .put(`/api/v1/channels/${channelId}/subscribers/self`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({
        fcmToken: 'token_v2',
        deliveryMode: 'immediate_preview',
      });

    expect(updateRes.status).toBe(200);
    expect(updateRes.body.deliveryMode).toBe('immediate_preview');

    // Update deviceName and deviceModel with nulls in other fields (as sent by mobile JSON serializers)
    const updateNameRes = await request(testEnv.ctx.app)
      .put(`/api/v1/channels/${channelId}/subscribers/self`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({
        fcmToken: null,
        deviceName: 'Renamed Subscriber Phone',
        deviceModel: 'Pixel 8 Pro',
        deliveryMode: null,
      });

    expect(updateNameRes.status).toBe(200);

    // Confirm no duplicate row created and updated name appears in channel detail
    const detailRes = await request(testEnv.ctx.app)
      .get(`/admin/api/channels/${channelId}`)
      .set('Cookie', authCookie);

    expect(detailRes.body.subscribers.length).toBe(1);
    expect(detailRes.body.subscribers[0].deviceName).toBe('Renamed Subscriber Phone');
    expect(detailRes.body.subscribers[0].deviceModel).toBe('Pixel 8 Pro');
  });

  it('individual subscriber revocation invalidates key immediately without affecting others', async () => {
    // Mint and activate Subscriber 1
    const mint1 = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`);
    const sub1Key = mint1.body.apiKey;
    const sub1Id = mint1.body.subscriberId;
    await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${sub1Key}`)
      .send({ fcmToken: 'fcm_1', deviceName: 'Sub 1' });

    // Mint and activate Subscriber 2
    const mint2 = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`);
    const sub2Key = mint2.body.apiKey;
    const sub2Id = mint2.body.subscriberId;
    await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${sub2Key}`)
      .send({ fcmToken: 'fcm_2', deviceName: 'Sub 2' });

    // Revoke only Subscriber 1 from Dashboard
    const revokeRes = await request(testEnv.ctx.app)
      .delete(`/admin/api/channels/${channelId}/subscribers/${sub1Id}`)
      .set('Cookie', authCookie);
    expect(revokeRes.status).toBe(200);

    // Verify revoked push was sent for sub 1
    expect(testEnv.mockPush.revokedCalls.length).toBe(1);
    expect(testEnv.mockPush.revokedCalls[0].tokens).toEqual(['fcm_1']);
    expect(testEnv.mockPush.revokedCalls[0].subscriberId).toBe(sub1Id);

    // Sub 1 key fails immediately (401)
    const sub1Call = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}`)
      .set('Authorization', `Bearer ${sub1Key}`);
    expect(sub1Call.status).toBe(401);

    // Sub 2 key continues working completely unaffected (200)
    const sub2Call = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}`)
      .set('Authorization', `Bearer ${sub2Key}`);
    expect(sub2Call.status).toBe(200);
    expect(sub2Call.body.channelId).toBe(channelId);

    // Relay phone continues working completely unaffected
    const relayCall = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}`)
      .set('Authorization', `Bearer ${relayKey}`);
    expect(relayCall.status).toBe(200);
  });

  it('blocks fcmToken-only auto-revocation and supersedes only when authorized via replacesSubscriberId', async () => {
    // Mint subscriber A and B on same channel (without replacesSubscriberId)
    const subA = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`);
    const subB = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`);

    // Init A with token "fcm_phone_xyz"
    await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subA.body.apiKey}`)
      .send({ fcmToken: 'fcm_phone_xyz', deviceName: 'My Phone' });

    const chAfterA = await request(testEnv.ctx.app)
      .get(`/admin/api/channels/${channelId}`)
      .set('Cookie', authCookie);
    const countA = chAfterA.body.subscriberCount;

    // Init B with SAME token "fcm_phone_xyz" but WITHOUT replacesSubscriberId -> must NOT revoke A
    await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subB.body.apiKey}`)
      .send({ fcmToken: 'fcm_phone_xyz', deviceName: 'Spoofed Phone' });

    const chAfterB = await request(testEnv.ctx.app)
      .get(`/admin/api/channels/${channelId}`)
      .set('Cookie', authCookie);
    expect(chAfterB.body.subscriberCount).toBe(countA + 1);

    // Sub A remains active (200)
    const checkAStillActive = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}`)
      .set('Authorization', `Bearer ${subA.body.apiKey}`);
    expect(checkAStillActive.status).toBe(200);

    // Mint C explicitly replacing A
    const subC = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`)
      .send({ replacesSubscriberId: subA.body.subscriberId });
    expect(subC.status).toBe(201);
    expect(subC.body.replacesSubscriberId).toBe(subA.body.subscriberId);

    const revokedCallsBefore = testEnv.mockPush.revokedCalls.length;

    // Init C with a brand-new FCM token (simulating reinstall) -> revokes A
    const initC = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subC.body.apiKey}`)
      .send({ fcmToken: 'fcm_reinstalled_new', deviceName: 'Reinstalled Phone' });
    expect(initC.status).toBe(200);

    // Count remains countA + 1 because A was replaced by C
    const chAfterC = await request(testEnv.ctx.app)
      .get(`/admin/api/channels/${channelId}`)
      .set('Cookie', authCookie);
    expect(chAfterC.body.subscriberCount).toBe(countA + 1);

    // Sub A key is now revoked (401) and received a channel_revoked push
    const checkARevoked = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}`)
      .set('Authorization', `Bearer ${subA.body.apiKey}`);
    expect(checkARevoked.status).toBe(401);

    expect(testEnv.mockPush.revokedCalls.length).toBe(revokedCallsBefore + 1);
    expect(testEnv.mockPush.revokedCalls[revokedCallsBefore].tokens).toEqual(['fcm_phone_xyz']);
    expect(testEnv.mockPush.revokedCalls[revokedCallsBefore].subscriberId).toBe(subA.body.subscriberId);

    // Sub C key is active (200)
    const checkC = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}`)
      .set('Authorization', `Bearer ${subC.body.apiKey}`);
    expect(checkC.status).toBe(200);

    // Minting with an already-revoked or non-existent replacesSubscriberId fails with 404
    const badReplace = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`)
      .send({ replacesSubscriberId: subA.body.subscriberId });
    expect(badReplace.status).toBe(404);
  });

  it('subscriber can silence channel or specific app and clear silences', async () => {
    const mintRes = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`);
    const subKey = mintRes.body.apiKey;
    const subId = mintRes.body.subscriberId;

    await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({ fcmToken: 'fcm_silence_test', deviceName: 'Phone', deliveryMode: 'battery_saver' });

    // Silence specific app "WhatsApp" for 1 hour
    const appSilenceRes = await request(testEnv.ctx.app)
      .put(`/api/v1/channels/${channelId}/subscribers/self/silence`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({ appName: 'WhatsApp', durationMs: 3600_000 });
    expect(appSilenceRes.status).toBe(200);
    expect(appSilenceRes.body.appName).toBe('WhatsApp');
    expect(appSilenceRes.body.silencedUntil).toBeGreaterThan(Date.now());

    expect(testEnv.ctx.services.subscriberService.isSubscriberSilenced(subId, 'whatsapp')).toBe(true);
    expect(testEnv.ctx.services.subscriberService.isSubscriberSilenced(subId, 'Telegram')).toBe(false);

    // Silence entire channel for 2 hours
    const chanSilenceRes = await request(testEnv.ctx.app)
      .put(`/api/v1/channels/${channelId}/subscribers/self/silence`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({ durationMs: 7200_000 });
    expect(chanSilenceRes.status).toBe(200);
    expect(chanSilenceRes.body.appName).toBeNull();

    expect(testEnv.ctx.services.subscriberService.isSubscriberSilenced(subId, 'Telegram')).toBe(true);
    expect(testEnv.ctx.services.subscriberService.isSubscriberSilenced(subId, null)).toBe(true);

    // GET silences
    const listRes = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}/subscribers/self/silence`)
      .set('Authorization', `Bearer ${subKey}`);
    expect(listRes.status).toBe(200);
    expect(listRes.body.channelSilencedUntil).toBeGreaterThan(Date.now());
    expect(listRes.body.silencedApps).toHaveLength(1);
    expect(listRes.body.silencedApps[0].appName).toBe('WhatsApp');

    // Clear channel-wide silence
    const delChanRes = await request(testEnv.ctx.app)
      .delete(`/api/v1/channels/${channelId}/subscribers/self/silence`)
      .set('Authorization', `Bearer ${subKey}`);
    expect(delChanRes.status).toBe(200);
    expect(testEnv.ctx.services.subscriberService.isSubscriberSilenced(subId, 'Telegram')).toBe(false);
    expect(testEnv.ctx.services.subscriberService.isSubscriberSilenced(subId, 'WhatsApp')).toBe(true);

    // Clear app-specific silence
    const delAppRes = await request(testEnv.ctx.app)
      .delete(`/api/v1/channels/${channelId}/subscribers/self/silence?appName=whatsapp`)
      .set('Authorization', `Bearer ${subKey}`);
    expect(delAppRes.status).toBe(200);
    expect(testEnv.ctx.services.subscriberService.isSubscriberSilenced(subId, 'WhatsApp')).toBe(false);
  });

  it('allows idempotent init only for matching retryNonce and fcmToken within 15m', async () => {
    const mintRes = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${relayKey}`);
    expect(mintRes.status).toBe(201);
    const subKey = mintRes.body.apiKey;
    const subId = mintRes.body.subscriberId;
    const retryNonce = 'sub_nonce_0123456789abcdef';

    // Initial activation
    const firstInit = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({ fcmToken: 'fcm_original', deviceName: 'Original Phone', retryNonce });
    expect(firstInit.status).toBe(200);

    // Retry with same retryNonce + fcmToken within 15m succeeds
    const sameTokenRetry = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({ fcmToken: 'fcm_original', deviceName: 'Original Phone Renamed', retryNonce });
    expect(sameTokenRetry.status).toBe(200);
    expect(sameTokenRetry.body.subscriberId).toBe(subId);

    // Replay with same fcmToken but missing or wrong retryNonce is rejected with 409
    const wrongNonceReplay = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({ fcmToken: 'fcm_original', deviceName: 'Spoofed Phone', retryNonce: 'wrong_nonce_1234567890' });
    expect(wrongNonceReplay.status).toBe(409);
    expect(wrongNonceReplay.body.error).toBe('subscriber_already_active');

    // Replay with different fcmToken is rejected with 409 even if retryNonce matches
    const differentTokenReplay = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({ fcmToken: 'fcm_attacker', deviceName: 'Attacker Phone', retryNonce });
    expect(differentTokenReplay.status).toBe(409);
    expect(differentTokenReplay.body.error).toBe('subscriber_already_active');

    // Simulate > 15 minutes elapsed since key creation
    testEnv.ctx.db
      .prepare('UPDATE subscribers SET created_at = ? WHERE subscriber_id = ?')
      .run(Date.now() - 16 * 60 * 1000, subId);

    const expiredRetry = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subKey}`)
      .send({ fcmToken: 'fcm_original', deviceName: 'Original Phone', retryNonce });
    expect(expiredRetry.status).toBe(409);
    expect(expiredRetry.body.error).toBe('init_window_expired');
  });
});
