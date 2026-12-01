import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import request from 'supertest';
import {
  createTestContext,
  VALID_TEST_SERVICE_ACCOUNT,
  VALID_TEST_CLIENT_CONFIG,
} from './helpers/testApp.js';

describe('Relay Provisioning & Device Auth (Tests 5 & 6)', () => {
  let testEnv: Awaited<ReturnType<typeof createTestContext>>;
  let authCookie: string;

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

    expect(testEnv.ctx.services.setupService.getState()).toBe('READY');
  });

  afterEach(() => {
    testEnv.cleanup();
  });

  it('POST /relays returns valid relay provisioning payload and stores only hash', async () => {
    const res = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Work Pixel', color: '#4F46E5' });

    expect(res.status).toBe(201);
    expect(res.body.channelId).toBeDefined();
    expect(res.body.expiresAt).toBeGreaterThan(Date.now());

    const qr = res.body.qrPayload;
    expect(qr.t).toBe('cn-relay');
    expect(qr.v).toBe(1);
    expect(qr.server.url).toBe('http://127.0.0.1:3000');
    expect(qr.channel.id).toBe(res.body.channelId);
    expect(qr.channel.name).toBe('Work Pixel');
    expect(qr.channel.color).toBe('#4F46E5');
    expect(qr.apiKey.startsWith('cnr_')).toBe(true);
    expect(qr.firebase.projectId).toBe('test-project-123');

    // Verify DB stores only hash, never raw key
    const channelInDb = testEnv.ctx.services.channelService.getChannelById(res.body.channelId);
    expect(channelInDb?.status).toBe('pending');
    expect(channelInDb?.api_key_hash).toBeDefined();
    expect(channelInDb?.api_key_hash).not.toBe(qr.apiKey);
  });

  it('relay/init activates the channel, allows idempotent retry only with matching retryNonce within 15m', async () => {
    const relayRes = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Work Pixel' });

    const { apiKey, channelId } = {
      apiKey: relayRes.body.qrPayload.apiKey,
      channelId: relayRes.body.channelId,
    };
    const retryNonce = 'relay_nonce_0123456789abcdef';

    // First init: pending -> active
    const init1 = await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${apiKey}`)
      .send({
        deviceName: 'Pixel 8 Pro',
        deviceModel: 'Google Pixel 8 Pro',
        osVersion: 'Android 16',
        appVersion: '1.0.0',
        fcmToken: 'relay_fcm_1',
        retryNonce,
      });

    expect(init1.status).toBe(200);
    expect(init1.body.channelId).toBe(channelId);
    expect(init1.body.channelName).toBe('Work Pixel');

    const channel1 = testEnv.ctx.services.channelService.getChannelById(channelId);
    expect(channel1?.status).toBe('active');
    expect(channel1?.relay_device_name).toBe('Pixel 8 Pro');

    // Second init with matching retryNonce within 15m succeeds
    const init2 = await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${apiKey}`)
      .send({
        deviceName: 'Pixel 8 Pro Updated',
        fcmToken: 'relay_fcm_1',
        retryNonce,
      });

    expect(init2.status).toBe(200);
    const channel2 = testEnv.ctx.services.channelService.getChannelById(channelId);
    expect(channel2?.relay_device_name).toBe('Pixel 8 Pro Updated');

    // Replay without retryNonce or with wrong retryNonce is rejected (409)
    const missingNonce = await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${apiKey}`)
      .send({ deviceName: 'Attacker Device', fcmToken: 'relay_fcm_attacker' });
    expect(missingNonce.status).toBe(409);
    expect(missingNonce.body.error).toBe('channel_already_active');

    const wrongNonce = await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${apiKey}`)
      .send({
        deviceName: 'Attacker Device',
        fcmToken: 'relay_fcm_1',
        retryNonce: 'wrong_nonce_0123456789abcdef',
      });
    expect(wrongNonce.status).toBe(409);
    expect(wrongNonce.body.error).toBe('channel_already_active');

    // Retry with matching retryNonce after 15m window expires is rejected (409)
    testEnv.ctx.db
      .prepare('UPDATE channels SET created_at = ? WHERE channel_id = ?')
      .run(Date.now() - 16 * 60 * 1000, channelId);

    const expiredRetry = await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${apiKey}`)
      .send({ deviceName: 'Pixel 8 Pro', fcmToken: 'relay_fcm_1', retryNonce });
    expect(expiredRetry.status).toBe(409);
    expect(expiredRetry.body.error).toBe('init_window_expired');
  });

  it('PUT /channels/:channelId/relay updates deviceName and dispatches relay_name_updated push to active subscribers', async () => {
    const relayRes = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Work Phone' });

    const { apiKey, channelId } = {
      apiKey: relayRes.body.qrPayload.apiKey,
      channelId: relayRes.body.channelId,
    };

    // Activate channel
    await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${apiKey}`)
      .send({ deviceName: 'Initial Pixel' });

    // Mint and activate a subscriber
    const mintRes = await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/keys`)
      .set('Authorization', `Bearer ${apiKey}`);
    const subApiKey = mintRes.body.apiKey;

    await request(testEnv.ctx.app)
      .post(`/api/v1/channels/${channelId}/subscribers/init`)
      .set('Authorization', `Bearer ${subApiKey}`)
      .send({
        fcmToken: 'fcm_subscriber_token_123',
        deviceName: 'Personal Galaxy',
      });

    testEnv.mockPush.reset();

    // Now relay updates its name via PUT /channels/:channelId/relay
    const updateRes = await request(testEnv.ctx.app)
      .put(`/api/v1/channels/${channelId}/relay`)
      .set('Authorization', `Bearer ${apiKey}`)
      .send({
        deviceName: 'Updated Work Pixel 9',
      });

    expect(updateRes.status).toBe(200);
    expect(updateRes.body.status).toBe('ok');
    expect(updateRes.body.relayDeviceName).toBe('Updated Work Pixel 9');

    // Verify DB updated
    const channel = testEnv.ctx.services.channelService.getChannelById(channelId);
    expect(channel?.relay_device_name).toBe('Updated Work Pixel 9');

    // Verify mockPush called
    expect(testEnv.mockPush.relayNameUpdatedCalls).toHaveLength(1);
    expect(testEnv.mockPush.relayNameUpdatedCalls[0].tokens).toEqual(['fcm_subscriber_token_123']);
    expect(testEnv.mockPush.relayNameUpdatedCalls[0].newRelayDeviceName).toBe('Updated Work Pixel 9');

    // Relay can fetch subscribers list via GET /api/v1/channels/:channelId and /subscribers
    const infoRes = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}`)
      .set('Authorization', `Bearer ${apiKey}`);
    expect(infoRes.status).toBe(200);
    expect(infoRes.body.subscribers).toBeDefined();
    expect(infoRes.body.subscribers).toHaveLength(1);
    expect(infoRes.body.subscribers[0].deviceName).toBe('Personal Galaxy');

    const subsRes = await request(testEnv.ctx.app)
      .get(`/api/v1/channels/${channelId}/subscribers`)
      .set('Authorization', `Bearer ${apiKey}`);
    expect(subsRes.status).toBe(200);
    expect(subsRes.body.subscribers).toHaveLength(1);
    expect(subsRes.body.subscribers[0].deviceName).toBe('Personal Galaxy');
  });

  it('expired pending channel init returns 410 provisioning_expired', async () => {
    const relayRes = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Old Pixel' });

    const { apiKey, channelId } = {
      apiKey: relayRes.body.qrPayload.apiKey,
      channelId: relayRes.body.channelId,
    };

    // Manually backdate pending_expires_at in DB
    testEnv.ctx.db
      .prepare('UPDATE channels SET pending_expires_at = ? WHERE channel_id = ?')
      .run(Date.now() - 1000, channelId);

    const initRes = await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${apiKey}`)
      .send({ deviceName: 'Pixel' });

    expect(initRes.status).toBe(410);
    expect(initRes.body.error).toBe('provisioning_expired');
  });

  it('revoked channel key gets 401', async () => {
    const relayRes = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Work Pixel' });

    const { apiKey, channelId } = {
      apiKey: relayRes.body.qrPayload.apiKey,
      channelId: relayRes.body.channelId,
    };

    await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${apiKey}`)
      .send({ deviceName: 'Pixel 8' });

    // Revoke channel
    await request(testEnv.ctx.app)
      .delete(`/admin/api/channels/${channelId}`)
      .set('Cookie', authCookie);

    // Call device endpoint with revoked key
    const res = await request(testEnv.ctx.app)
      .delete(`/api/v1/channels/${channelId}`)
      .set('Authorization', `Bearer ${apiKey}`);

    expect(res.status).toBe(401);
    expect(res.body.error).toBe('invalid_api_key');
  });

  it('rejects missing or invalid key with 401', async () => {
    const relayRes = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Work Pixel' });

    const channelId = relayRes.body.channelId;

    // No auth header
    const noAuth = await request(testEnv.ctx.app).delete(`/api/v1/channels/${channelId}`);
    expect(noAuth.status).toBe(401);

    // Invalid key
    const badAuth = await request(testEnv.ctx.app)
      .delete(`/api/v1/channels/${channelId}`)
      .set('Authorization', 'Bearer cnr_invalid_fake_key_123');
    expect(badAuth.status).toBe(401);
  });

  it('returns 403 channel_mismatch when key of channel A is used for channel B', async () => {
    // Create channel A and activate it
    const resA = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Channel A' });
    const keyA = resA.body.qrPayload.apiKey;
    await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${keyA}`)
      .send({ deviceName: 'Device A' });

    // Create channel B and activate it
    const resB = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Channel B' });
    const keyB = resB.body.qrPayload.apiKey;
    await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${keyB}`)
      .send({ deviceName: 'Device B' });

    // Attempt to access channel B with key A
    const mismatchRes = await request(testEnv.ctx.app)
      .delete(`/api/v1/channels/${resB.body.channelId}`)
      .set('Authorization', `Bearer ${keyA}`);

    expect(mismatchRes.status).toBe(403);
    expect(mismatchRes.body.error).toBe('channel_mismatch');
  });

  it('device routes return 409 when state is not READY', async () => {
    // Force state out of READY by deleting service account
    testEnv.ctx.services.firebaseConfigService.deleteSecret('firebase_service_account');
    await testEnv.ctx.services.firebaseAdminService.reload();
    expect(testEnv.ctx.services.setupService.getState()).toBe('NEEDS_FIREBASE');

    const res = await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', 'Bearer cnr_test')
      .send({});

    expect(res.status).toBe(409);
    expect(res.body.error).toBe('invalid_state');
    expect(res.body.state).toBe('NEEDS_FIREBASE');
  });

  it('relay init stores fcm_token and revoking channel sends channel_revoked push to relay', async () => {
    // 1. Create relay
    const createRes = await request(testEnv.ctx.app)
      .post('/admin/api/relays')
      .set('Cookie', authCookie)
      .send({ name: 'Relay Push Test' });
    expect(createRes.status).toBe(201);
    const channelId = createRes.body.channelId;
    const relayKey = createRes.body.qrPayload.apiKey;

    // 2. Init relay with fcmToken
    const initRes = await request(testEnv.ctx.app)
      .post('/api/v1/relay/init')
      .set('Authorization', `Bearer ${relayKey}`)
      .send({
        deviceName: 'Pixel 9 Pro',
        fcmToken: 'fcm_relay_token_123',
      });
    expect(initRes.status).toBe(200);

    // Verify stored in DB
    const channelInDb = testEnv.ctx.db.prepare('SELECT fcm_token FROM channels WHERE channel_id = ?').get(channelId) as { fcm_token: string };
    expect(channelInDb.fcm_token).toBe('fcm_relay_token_123');

    // 3. Revoke channel from admin
    const revokeRes = await request(testEnv.ctx.app)
      .delete(`/admin/api/channels/${channelId}`)
      .set('Cookie', authCookie);
    expect(revokeRes.status).toBe(200);

    // 4. Verify push was dispatched containing relay token
    expect(testEnv.mockPush.revokedCalls.length).toBe(1);
    expect(testEnv.mockPush.revokedCalls[0].tokens).toContain('fcm_relay_token_123');
  });
});
