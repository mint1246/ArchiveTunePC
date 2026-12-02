import assert from "node:assert/strict";
import test from "node:test";
import {
  connectedDeviceFromAttachment,
  deduplicateConnectedDevices,
  sanitizeDeviceCommand,
  sanitizeDeviceName,
  sanitizeDevicePlatform,
  sanitizeDevicePlaybackState,
} from "../.wrangler/test-dist/devices.js";

test("sanitizes device platform and name with sensible defaults", () => {
  assert.equal(sanitizeDevicePlatform("Windows"), "windows");
  assert.equal(sanitizeDevicePlatform("ANDROID"), "android");
  assert.equal(sanitizeDevicePlatform("toaster"), "unknown");
  assert.equal(sanitizeDeviceName("  Mint's\nPC  ", "windows"), "Mint's PC");
  assert.equal(sanitizeDeviceName("   ", "android"), "Android phone");
});

test("sanitizes playback state and clamps values", () => {
  const state = sanitizeDevicePlaybackState(
    {
      isPlaying: true,
      songId: "abc123",
      title: "Track",
      artist: "Artist",
      artworkUrl: "https://example.com/art.jpg",
      positionMs: -50,
      durationMs: 180_000,
      volume: 1.5,
      shuffleEnabled: true,
      repeatMode: "ALL",
      canSkipNext: true,
      canSkipPrevious: false,
    },
    9_000,
  );
  assert.deepEqual(state, {
    isPlaying: true,
    songId: "abc123",
    title: "Track",
    artist: "Artist",
    artworkUrl: "https://example.com/art.jpg",
    positionMs: 0,
    durationMs: 180_000,
    volume: 1,
    shuffleEnabled: true,
    repeatMode: "all",
    canSkipNext: true,
    canSkipPrevious: false,
    updatedAt: 9_000,
  });

  const insecureArt = sanitizeDevicePlaybackState({ artworkUrl: "http://evil.invalid/a.png" }, 10);
  assert.equal(insecureArt.artworkUrl, undefined);
});

test("sanitizes device commands and validates required payloads", () => {
  assert.equal(sanitizeDeviceCommand({ action: "seek", targetDeviceId: "pc-1" }, "phone-1"), null);
  assert.equal(sanitizeDeviceCommand({ action: "play_song", targetDeviceId: "pc-1" }, "phone-1"), null);

  const seek = sanitizeDeviceCommand(
    { action: "seek", targetDeviceId: "pc-1", positionMs: 42_500, commandId: "cmd-1" },
    "phone-1",
    undefined,
    5_000,
  );
  assert.deepEqual(seek, {
    commandId: "cmd-1",
    targetDeviceId: "pc-1",
    fromDeviceId: "phone-1",
    action: "seek",
    sentAt: 5_000,
    positionMs: 42_500,
  });

  const transfer = sanitizeDeviceCommand(
    { action: "transfer_to", targetDeviceId: "pc-1" },
    "phone-1",
    undefined,
    6_000,
  );
  assert.equal(transfer?.destinationDeviceId, "phone-1");

  const queue = sanitizeDeviceCommand(
    {
      action: "play_queue",
      targetDeviceId: "pc-1",
      positionMs: 12_000,
      autoPlay: true,
      queue: {
        title: "Mix",
        currentIndex: 99,
        items: [{ id: "v1", title: "One", artist: "A" }],
      },
    },
    "phone-1",
    undefined,
    7_000,
  );
  assert.equal(queue?.queue?.currentIndex, 0);
  assert.deepEqual(queue?.queue?.items, [{ id: "v1", title: "One", artists: [{ name: "A" }] }]);
});

test("deduplicates devices keeping newest connection and falls back to presence", () => {
  const devices = deduplicateConnectedDevices([
    {
      userId: "u1",
      deviceId: "phone-1",
      deviceName: "Old Phone",
      platform: "android",
      connectedAt: 100,
      presence: { online: true, songId: "s1", title: "Song 1" },
    },
    {
      userId: "u1",
      deviceId: "phone-1",
      deviceName: "Pixel 9",
      platform: "android",
      connectedAt: 200,
      presence: { online: true },
      playback: { isPlaying: true, songId: "s2", title: "Song 2", positionMs: 5000, durationMs: 60000, updatedAt: 250 },
    },
    {
      userId: "u1",
      deviceId: "pc-1",
      connectedAt: 150,
      presence: { online: true, songId: "s3", title: "Legacy Client" },
    },
  ]);

  assert.equal(devices.length, 2);
  assert.equal(devices[0].deviceId, "pc-1");
  assert.equal(devices[0].playback.title, "Legacy Client");
  assert.equal(devices[1].deviceId, "phone-1");
  assert.equal(devices[1].name, "Pixel 9");
  assert.equal(devices[1].playback.songId, "s2");

  const legacy = connectedDeviceFromAttachment({
    userId: "u1",
    deviceId: "old-1",
    connectedAt: 50,
    presence: { online: true, songId: "x", title: "Legacy" },
  });
  assert.equal(legacy.name, "ArchiveTune device");
  assert.equal(legacy.playback.isPlaying, true);
});
