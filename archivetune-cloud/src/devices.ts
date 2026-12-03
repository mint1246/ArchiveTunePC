import type {
  ConnectedDevice,
  DeviceCommand,
  DeviceCommandAction,
  DevicePlaybackState,
  DevicePlatform,
  DeviceRepeatMode,
  SharedQueueWire,
  SharedSongWire,
  SocketAttachment,
} from "./types";

const VALID_PLATFORMS = new Set<DevicePlatform>([
  "android",
  "windows",
  "linux",
  "macos",
  "ios",
  "unknown",
]);

const VALID_REPEAT_MODES = new Set<DeviceRepeatMode>(["off", "all", "one"]);

const VALID_COMMAND_ACTIONS = new Set<DeviceCommandAction>([
  "play",
  "pause",
  "toggle_play_pause",
  "next",
  "previous",
  "seek",
  "set_volume",
  "set_shuffle",
  "set_repeat",
  "play_song",
  "play_queue",
  "jump_to_index",
  "transfer_to",
]);

const MAX_DURATION_MS = 86_400_000;
const MAX_DEVICE_QUEUE_ITEMS = 500;

export function sanitizeDevicePlatform(value: unknown): DevicePlatform {
  if (typeof value !== "string") return "unknown";
  const normalized = value.trim().toLowerCase() as DevicePlatform;
  return VALID_PLATFORMS.has(normalized) ? normalized : "unknown";
}

export function defaultDeviceName(platform: DevicePlatform): string {
  switch (platform) {
    case "android":
      return "Android phone";
    case "windows":
      return "Windows PC";
    case "linux":
      return "Linux PC";
    case "macos":
      return "Mac";
    case "ios":
      return "iPhone";
    default:
      return "ArchiveTune device";
  }
}

export function sanitizeDeviceName(value: unknown, platform: DevicePlatform): string {
  if (typeof value === "string") {
    const cleaned = value.replace(/[\r\n\t]+/g, " ").trim().slice(0, 80);
    if (cleaned.length > 0) return cleaned;
  }
  return defaultDeviceName(platform);
}

export function sanitizeDevicePlaybackState(
  value: unknown,
  now: number = Date.now(),
): DevicePlaybackState {
  if (!isRecord(value)) {
    return { isPlaying: false, positionMs: 0, durationMs: 0, updatedAt: now };
  }
  const result: DevicePlaybackState = {
    isPlaying: value.isPlaying === true,
    positionMs: sanitizeMillis(value.positionMs),
    durationMs: sanitizeMillis(value.durationMs),
    updatedAt: now,
  };
  if (typeof value.songId === "string" && value.songId.trim().length > 0) {
    result.songId = value.songId.trim().slice(0, 256);
  }
  if (typeof value.title === "string" && value.title.trim().length > 0) {
    result.title = value.title.trim().slice(0, 256);
  }
  if (typeof value.artist === "string" && value.artist.trim().length > 0) {
    result.artist = value.artist.trim().slice(0, 256);
  }
  if (typeof value.artworkUrl === "string" && value.artworkUrl.startsWith("https://")) {
    result.artworkUrl = value.artworkUrl.slice(0, 2048);
  }
  if (typeof value.volume === "number" && Number.isFinite(value.volume)) {
    result.volume = Math.max(0, Math.min(1, value.volume));
  }
  if (typeof value.shuffleEnabled === "boolean") {
    result.shuffleEnabled = value.shuffleEnabled;
  }
  if (typeof value.repeatMode === "string") {
    const normalized = value.repeatMode.trim().toLowerCase() as DeviceRepeatMode;
    if (VALID_REPEAT_MODES.has(normalized)) result.repeatMode = normalized;
  }
  if (typeof value.canSkipNext === "boolean") {
    result.canSkipNext = value.canSkipNext;
  }
  if (typeof value.canSkipPrevious === "boolean") {
    result.canSkipPrevious = value.canSkipPrevious;
  }
  const queue = sanitizeSharedQueue(value.queue);
  if (queue) {
    result.queue = queue;
  }
  return result;
}

export function sanitizeDeviceCommand(
  value: unknown,
  fromDeviceId: string,
  targetDeviceIdOverride?: string,
  now: number = Date.now(),
): DeviceCommand | null {
  if (!isRecord(value)) return null;
  const rawAction = typeof value.action === "string" ? value.action.trim().toLowerCase() : "";
  if (!VALID_COMMAND_ACTIONS.has(rawAction as DeviceCommandAction)) return null;
  const action = rawAction as DeviceCommandAction;

  const targetDeviceId = (
    targetDeviceIdOverride ??
    (typeof value.targetDeviceId === "string" ? value.targetDeviceId : "")
  ).trim().slice(0, 128);
  if (!targetDeviceId || !/^[A-Za-z0-9._-]{1,128}$/.test(targetDeviceId)) return null;

  const commandId =
    typeof value.commandId === "string" && value.commandId.trim().length > 0
      ? value.commandId.trim().slice(0, 64)
      : crypto.randomUUID();

  const command: DeviceCommand = {
    commandId,
    targetDeviceId,
    fromDeviceId: fromDeviceId.slice(0, 128),
    action,
    sentAt: now,
  };

  if (typeof value.positionMs === "number" && Number.isFinite(value.positionMs)) {
    command.positionMs = sanitizeMillis(value.positionMs);
  }
  if (typeof value.volume === "number" && Number.isFinite(value.volume)) {
    command.volume = Math.max(0, Math.min(1, value.volume));
  }
  if (typeof value.shuffleEnabled === "boolean") {
    command.shuffleEnabled = value.shuffleEnabled;
  }
  if (typeof value.repeatMode === "string") {
    const normalized = value.repeatMode.trim().toLowerCase() as DeviceRepeatMode;
    if (VALID_REPEAT_MODES.has(normalized)) command.repeatMode = normalized;
  }
  if (typeof value.autoPlay === "boolean") {
    command.autoPlay = value.autoPlay;
  }
  if (typeof value.queueIndex === "number" && Number.isFinite(value.queueIndex)) {
    command.queueIndex = Math.max(0, Math.min(10_000, Math.trunc(value.queueIndex)));
  }
  if (action === "play_song") {
    const song = sanitizeSharedSong(value.song);
    if (!song) return null;
    command.song = song;
  }
  if (action === "jump_to_index") {
    if (command.queueIndex === undefined) return null;
    const song = sanitizeSharedSong(value.song);
    if (song) command.song = song;
  }
  if (action === "play_queue") {
    const queue = sanitizeSharedQueue(value.queue);
    if (!queue) return null;
    command.queue = queue;
  }
  if (action === "transfer_to") {
    const destination =
      typeof value.destinationDeviceId === "string" && value.destinationDeviceId.trim().length > 0
        ? value.destinationDeviceId.trim().slice(0, 128)
        : fromDeviceId.slice(0, 128);
    if (!/^[A-Za-z0-9._-]{1,128}$/.test(destination)) return null;
    command.destinationDeviceId = destination;
  }
  if (action === "seek" && command.positionMs === undefined) return null;
  if (action === "set_volume" && command.volume === undefined) return null;
  if (action === "set_shuffle" && command.shuffleEnabled === undefined) return null;
  if (action === "set_repeat" && command.repeatMode === undefined) return null;

  return command;
}

export function connectedDeviceFromAttachment(attachment: SocketAttachment): ConnectedDevice {
  const platform = sanitizeDevicePlatform(attachment.platform);
  const name = sanitizeDeviceName(attachment.deviceName, platform);
  const playback: DevicePlaybackState = attachment.playback ?? {
    isPlaying: Boolean(attachment.presence.songId),
    songId: attachment.presence.songId,
    title: attachment.presence.title,
    artist: attachment.presence.artist,
    artworkUrl: attachment.presence.artworkUrl,
    positionMs: 0,
    durationMs: 0,
    updatedAt: attachment.presence.updatedAt ?? attachment.connectedAt,
  };
  return {
    deviceId: attachment.deviceId,
    name,
    platform,
    connectedAt: attachment.connectedAt,
    playback,
  };
}

export function deduplicateConnectedDevices(attachments: SocketAttachment[]): ConnectedDevice[] {
  const byDevice = new Map<string, SocketAttachment>();
  for (const attachment of attachments) {
    const existing = byDevice.get(attachment.deviceId);
    if (!existing || attachment.connectedAt >= existing.connectedAt) {
      byDevice.set(attachment.deviceId, attachment);
    }
  }
  return Array.from(byDevice.values())
    .sort((a, b) => a.connectedAt - b.connectedAt)
    .map(connectedDeviceFromAttachment);
}

function sanitizeMillis(value: unknown): number {
  if (typeof value !== "number" || !Number.isFinite(value)) return 0;
  return Math.max(0, Math.min(MAX_DURATION_MS, Math.round(value)));
}

function sanitizeSharedSong(value: unknown): SharedSongWire | null {
  if (!isRecord(value)) return null;
  const id = typeof value.id === "string" ? value.id.trim().slice(0, 256) : "";
  const title = typeof value.title === "string" ? value.title.trim().slice(0, 256) : "";
  if (!id || !title) return null;

  const artists: Array<{ name: string }> = [];
  if (Array.isArray(value.artists)) {
    for (const entry of value.artists.slice(0, 10)) {
      if (isRecord(entry) && typeof entry.name === "string" && entry.name.trim().length > 0) {
        artists.push({ name: entry.name.trim().slice(0, 128) });
      }
    }
  } else if (typeof value.artist === "string" && value.artist.trim().length > 0) {
    artists.push({ name: value.artist.trim().slice(0, 128) });
  }

  const song: SharedSongWire = { id, title, artists };
  const rawArt = typeof value.artworkUri === "string"
    ? value.artworkUri
    : (typeof value.artworkUrl === "string" ? value.artworkUrl : undefined);
  if (rawArt && rawArt.startsWith("https://")) {
    song.artworkUri = rawArt.slice(0, 2048);
  }
  if (typeof value.durationMs === "number" && Number.isFinite(value.durationMs) && value.durationMs > 0) {
    song.durationMs = sanitizeMillis(value.durationMs);
  }
  return song;
}

function sanitizeSharedQueue(value: unknown): SharedQueueWire | null {
  if (!isRecord(value) || !Array.isArray(value.items)) return null;
  const items: SharedSongWire[] = [];
  for (const entry of value.items.slice(0, MAX_DEVICE_QUEUE_ITEMS)) {
    const song = sanitizeSharedSong(entry);
    if (song) items.push(song);
  }
  if (items.length === 0) return null;
  const rawIndex = typeof value.currentIndex === "number" && Number.isFinite(value.currentIndex)
    ? Math.trunc(value.currentIndex)
    : 0;
  const currentIndex = Math.max(0, Math.min(items.length - 1, rawIndex));
  const queue: SharedQueueWire = { currentIndex, items };
  if (typeof value.title === "string" && value.title.trim().length > 0) {
    queue.title = value.title.trim().slice(0, 160);
  }
  return queue;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
