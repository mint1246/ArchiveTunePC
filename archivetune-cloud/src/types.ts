export interface Env {
  DB: D1Database;
  USER_HUB: DurableObjectNamespace;
  DISCORD_CLIENT_ID: string;
  DISCORD_CLIENT_SECRET: string;
  OAUTH_STATE_SECRET: string;
  SESSION_PEPPER: string;
}

export interface SocialUser {
  id: string;
  discordId: string;
  username: string;
  displayName: string | null;
  avatarUrl: string | null;
}

export interface SessionUser extends SocialUser {
  sessionHash: string;
}

export interface Presence {
  online: boolean;
  songId?: string;
  title?: string;
  artist?: string;
  artworkUrl?: string;
  partyJoinable?: boolean;
  updatedAt?: number;
}

export type DevicePlatform = "android" | "windows" | "linux" | "macos" | "ios" | "unknown";

export type DeviceRepeatMode = "off" | "all" | "one";

export interface DevicePlaybackState {
  isPlaying: boolean;
  songId?: string;
  title?: string;
  artist?: string;
  artworkUrl?: string;
  positionMs: number;
  durationMs: number;
  volume?: number;
  shuffleEnabled?: boolean;
  repeatMode?: DeviceRepeatMode;
  canSkipNext?: boolean;
  canSkipPrevious?: boolean;
  queue?: SharedQueueWire;
  updatedAt: number;
}

export interface ConnectedDevice {
  deviceId: string;
  name: string;
  platform: DevicePlatform;
  connectedAt: number;
  playback: DevicePlaybackState;
}

export interface SharedSongWire {
  id: string;
  title: string;
  artists: Array<{ name: string }>;
  artworkUri?: string;
  durationMs?: number;
}

export interface SharedQueueWire {
  title?: string;
  currentIndex: number;
  items: SharedSongWire[];
}

export type DeviceCommandAction =
  | "play"
  | "pause"
  | "toggle_play_pause"
  | "next"
  | "previous"
  | "seek"
  | "set_volume"
  | "set_shuffle"
  | "set_repeat"
  | "play_song"
  | "play_queue"
  | "jump_to_index"
  | "transfer_to";

export interface DeviceCommand {
  commandId: string;
  targetDeviceId: string;
  fromDeviceId: string;
  action: DeviceCommandAction;
  sentAt: number;
  positionMs?: number;
  volume?: number;
  shuffleEnabled?: boolean;
  repeatMode?: DeviceRepeatMode;
  autoPlay?: boolean;
  queueIndex?: number;
  song?: SharedSongWire;
  queue?: SharedQueueWire;
  destinationDeviceId?: string;
}

export interface SocketAttachment {
  userId: string;
  deviceId: string;
  deviceName?: string;
  platform?: DevicePlatform;
  connectedAt: number;
  presence: Presence;
  playback?: DevicePlaybackState;
}
