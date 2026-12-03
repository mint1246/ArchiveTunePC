import { DurableObject } from "cloudflare:workers";
import type { ConnectedDevice, DeviceCommand, Env, Presence, SharedQueueWire, SocketAttachment } from "./types";
import {
  deduplicateConnectedDevices,
  sanitizeDeviceCommand,
  sanitizeDeviceName,
  sanitizeDevicePlatform,
  sanitizeDevicePlaybackState,
} from "./devices";
import { friendIds } from "./social";

export class UserHub extends DurableObject<Env> {
  private userId: string | null = null;
  private deviceQueues = new Map<string, SharedQueueWire>();

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    if (url.pathname === "/connect") return this.connectWebSocket(request);
    if (url.pathname === "/snapshot") return this.snapshotResponse();
    if (url.pathname === "/devices") return this.devicesResponse();
    if (url.pathname === "/device-command") return this.httpDeviceCommand(request);
    if (url.pathname === "/friend-presence") return this.receiveFriendPresence(request);
    if (url.pathname === "/notification") return this.broadcastJson(await request.json());
    if (url.pathname === "/party-invite") return this.partyInvite(request);
    return new Response("not found", { status: 404 });
  }

  async webSocketMessage(webSocket: WebSocket, message: ArrayBuffer | string): Promise<void> {
    if (typeof message !== "string") return;
    let value: unknown;
    try {
      value = JSON.parse(message);
    } catch {
      return;
    }
    if (!isRecord(value)) return;
    const type = value.type;
    if (type === "ping") {
      webSocket.send(JSON.stringify({ type: "pong", at: Date.now() }));
      return;
    }

    const attachment = webSocket.deserializeAttachment() as SocketAttachment | null;
    if (!attachment) return;

    if (type === "presence.update") {
      const presence = sanitizePresence(value.presence);
      attachment.presence = { ...presence, online: true, updatedAt: Date.now() };
      webSocket.serializeAttachment(attachment);
      await this.publishPresence();
      if (!attachment.playback) {
        this.broadcastDevices();
      }
      return;
    }

    if (type === "device.hello") {
      const platform = sanitizeDevicePlatform(value.platform ?? attachment.platform);
      const name = sanitizeDeviceName(value.name ?? attachment.deviceName, platform);
      attachment.platform = platform;
      attachment.deviceName = name;
      webSocket.serializeAttachment(attachment);
      this.broadcastDevices();
      return;
    }

    if (type === "device.state") {
      const sanitized = sanitizeDevicePlaybackState(value.playback);
      const { queue, ...compactPlayback } = sanitized;
      if (queue) {
        this.deviceQueues.set(attachment.deviceId, queue);
      } else {
        this.deviceQueues.delete(attachment.deviceId);
      }
      attachment.playback = compactPlayback;
      webSocket.serializeAttachment(attachment);
      this.broadcastDevices();
      return;
    }

    if (type === "device.command") {
      const command = sanitizeDeviceCommand(value, attachment.deviceId);
      if (!command) {
        webSocket.send(
          JSON.stringify({
            type: "device.command_result",
            commandId: typeof value.commandId === "string" ? value.commandId.slice(0, 64) : "",
            targetDeviceId: typeof value.targetDeviceId === "string" ? value.targetDeviceId.slice(0, 128) : "",
            delivered: false,
            error: "invalid device command",
          }),
        );
        return;
      }
      if (command.targetDeviceId === attachment.deviceId) {
        webSocket.send(
          JSON.stringify({
            type: "device.command_result",
            commandId: command.commandId,
            targetDeviceId: command.targetDeviceId,
            delivered: false,
            error: "cannot target the same device",
          }),
        );
        return;
      }
      const delivered = this.deliverDeviceCommand(command, webSocket);
      webSocket.send(
        JSON.stringify({
          type: "device.command_result",
          commandId: command.commandId,
          targetDeviceId: command.targetDeviceId,
          delivered,
          ...(delivered ? {} : { error: "device is offline" }),
        }),
      );
      return;
    }
  }

  async webSocketClose(
    webSocket: WebSocket,
    _code: number,
    _reason: string,
    _wasClean: boolean,
  ): Promise<void> {
    try {
      webSocket.close();
    } catch {
      // Already closed.
    }
    this.broadcastDevices(webSocket);
    await this.publishPresence(webSocket);
  }

  async webSocketError(webSocket: WebSocket): Promise<void> {
    try {
      webSocket.close(1011, "websocket error");
    } catch {
      // Already closed.
    }
    this.broadcastDevices(webSocket);
    await this.publishPresence(webSocket);
  }

  private async connectWebSocket(request: Request): Promise<Response> {
    const userId = request.headers.get("x-archivetune-user-id") ?? "";
    const deviceId = (request.headers.get("x-archivetune-device-id") ?? "").slice(0, 128);
    if (!userId || !deviceId) return new Response("bad request", { status: 400 });
    if (this.userId && this.userId !== userId) return new Response("user mismatch", { status: 409 });
    this.userId = userId;

    const platform = sanitizeDevicePlatform(request.headers.get("x-archivetune-device-platform"));
    const deviceName = sanitizeDeviceName(request.headers.get("x-archivetune-device-name"), platform);

    // Replace any stale socket from the same deviceId so reconnects do not leave duplicates.
    for (const existing of this.ctx.getWebSockets()) {
      const existingAttachment = existing.deserializeAttachment() as SocketAttachment | null;
      if (existingAttachment?.deviceId === deviceId) {
        try {
          existing.close(1000, "replaced by new connection");
        } catch {
          // Ignore close failures on stale sockets.
        }
      }
    }

    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    this.ctx.acceptWebSocket(server);
    const now = Date.now();
    const attachment: SocketAttachment = {
      userId,
      deviceId,
      deviceName,
      platform,
      connectedAt: now,
      presence: { online: true, updatedAt: now },
      playback: { isPlaying: false, positionMs: 0, durationMs: 0, updatedAt: now },
    };
    server.serializeAttachment(attachment);
    server.send(JSON.stringify({ type: "ready", userId, deviceId }));

    await this.sendInitialFriendPresence(server, userId);
    server.send(JSON.stringify({ type: "devices.initial", devices: this.listDevices(), serverAt: Date.now() }));
    this.broadcastDevices(undefined, server);
    await this.publishPresence();
    return new Response(null, { status: 101, webSocket: client });
  }

  private async sendInitialFriendPresence(socket: WebSocket, userId: string): Promise<void> {
    const ids = await friendIds(this.env, userId);
    const snapshots = await Promise.all(
      ids.slice(0, 100).map(async (friendId) => {
        const stub = this.env.USER_HUB.get(this.env.USER_HUB.idFromName(friendId));
        const response = await stub.fetch("https://user-hub.internal/snapshot");
        if (!response.ok) return { userId: friendId, presence: { online: false } as Presence };
        return { userId: friendId, presence: await response.json<Presence>() };
      }),
    );
    socket.send(JSON.stringify({ type: "presence.initial", friends: snapshots }));
  }

  private snapshotResponse(): Response {
    return Response.json(this.aggregatePresence());
  }

  private devicesResponse(): Response {
    return Response.json({ devices: this.listDevices(), serverAt: Date.now() });
  }

  private async httpDeviceCommand(request: Request): Promise<Response> {
    const body = await request.json<{
      fromDeviceId?: string;
      targetDeviceId?: string;
      command?: unknown;
    }>().catch(() => null);
    if (!body || !isRecord(body)) return Response.json({ error: "invalid device command" }, { status: 400 });
    const fromDeviceId = typeof body.fromDeviceId === "string" && body.fromDeviceId.trim().length > 0
      ? body.fromDeviceId.trim().slice(0, 128)
      : "rest";
    const targetDeviceId = typeof body.targetDeviceId === "string" ? body.targetDeviceId : undefined;
    const command = sanitizeDeviceCommand(body.command ?? body, fromDeviceId, targetDeviceId);
    if (!command) return Response.json({ error: "invalid device command" }, { status: 400 });
    const delivered = this.deliverDeviceCommand(command);
    if (!delivered) return Response.json({ error: "device is offline" }, { status: 409 });
    return Response.json({ delivered: true, commandId: command.commandId });
  }

  private async receiveFriendPresence(request: Request): Promise<Response> {
    const value = await request.json<{ userId?: string; presence?: Presence }>();
    if (!value.userId || !value.presence) return new Response("bad request", { status: 400 });
    return this.broadcastJson({
      type: "friend_presence",
      userId: value.userId,
      presence: value.presence,
    });
  }

  private async partyInvite(request: Request): Promise<Response> {
    if (this.ctx.getWebSockets().length === 0) return new Response("offline", { status: 409 });
    const value = await request.json();
    return this.broadcastJson({ type: "party_invite", ...asObject(value) });
  }

  private async publishPresence(excludeSocket?: WebSocket): Promise<void> {
    const userId = this.resolveUserId();
    if (!userId) return;
    const presence = this.aggregatePresence(excludeSocket);
    const ids = await friendIds(this.env, userId);
    await Promise.all(
      ids.map(async (friendId) => {
        const stub = this.env.USER_HUB.get(this.env.USER_HUB.idFromName(friendId));
        await stub.fetch("https://user-hub.internal/friend-presence", {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ userId, presence }),
        }).catch(() => undefined);
      }),
    );
  }

  private resolveUserId(): string | null {
    if (this.userId) return this.userId;
    for (const socket of this.ctx.getWebSockets()) {
      const attachment = socket.deserializeAttachment() as SocketAttachment | null;
      if (attachment?.userId) {
        this.userId = attachment.userId;
        return this.userId;
      }
    }
    return null;
  }

  private aggregatePresence(excludeSocket?: WebSocket): Presence {
    const attachments = this.ctx.getWebSockets()
      .filter((socket) => socket !== excludeSocket)
      .map((socket) => socket.deserializeAttachment() as SocketAttachment | null)
      .filter((value): value is SocketAttachment => !!value);
    if (attachments.length === 0) return { online: false, updatedAt: Date.now() };
    const latest = attachments.reduce((best, current) =>
      (current.presence.updatedAt ?? current.connectedAt) > (best.presence.updatedAt ?? best.connectedAt)
        ? current
        : best,
    );
    return { ...latest.presence, online: true };
  }

  private listDevices(excludeSocket?: WebSocket): ConnectedDevice[] {
    const attachments = this.ctx.getWebSockets()
      .filter((socket) => socket !== excludeSocket)
      .map((socket) => socket.deserializeAttachment() as SocketAttachment | null)
      .filter((value): value is SocketAttachment => !!value);
    const activeIds = new Set(attachments.map((attachment) => attachment.deviceId));
    for (const deviceId of Array.from(this.deviceQueues.keys())) {
      if (!activeIds.has(deviceId)) {
        this.deviceQueues.delete(deviceId);
      }
    }
    return deduplicateConnectedDevices(attachments).map((device) => {
      const queue = this.deviceQueues.get(device.deviceId);
      return queue
        ? { ...device, playback: { ...device.playback, queue } }
        : device;
    });
  }

  private broadcastDevices(excludeFromList?: WebSocket, skipSendTo?: WebSocket): void {
    const payload = JSON.stringify({
      type: "devices.update",
      devices: this.listDevices(excludeFromList),
      serverAt: Date.now(),
    });
    for (const socket of this.ctx.getWebSockets()) {
      if (socket === excludeFromList || socket === skipSendTo) continue;
      try {
        socket.send(payload);
      } catch {
        // A close/error callback will eventually prune this socket.
      }
    }
  }

  private deliverDeviceCommand(command: DeviceCommand, excludeSocket?: WebSocket): boolean {
    const encoded = JSON.stringify({ type: "device.command", command });
    let delivered = false;
    for (const socket of this.ctx.getWebSockets()) {
      if (socket === excludeSocket) continue;
      const attachment = socket.deserializeAttachment() as SocketAttachment | null;
      if (attachment?.deviceId !== command.targetDeviceId) continue;
      try {
        socket.send(encoded);
        delivered = true;
      } catch {
        // Ignore dead sockets; close/error callbacks will prune them.
      }
    }
    return delivered;
  }

  private broadcastJson(payload: unknown): Response {
    const sockets = this.ctx.getWebSockets();
    const encoded = JSON.stringify(payload);
    for (const socket of sockets) {
      try {
        socket.send(encoded);
      } catch {
        // A close/error callback will eventually prune this socket.
      }
    }
    return Response.json({ delivered: sockets.length });
  }
}

function sanitizePresence(value: unknown): Presence {
  if (!isRecord(value)) return { online: true };
  const result: Presence = { online: true };
  if (typeof value.songId === "string") result.songId = value.songId.slice(0, 256);
  if (typeof value.title === "string") result.title = value.title.slice(0, 256);
  if (typeof value.artist === "string") result.artist = value.artist.slice(0, 256);
  if (typeof value.artworkUrl === "string" && value.artworkUrl.startsWith("https://")) {
    result.artworkUrl = value.artworkUrl.slice(0, 2048);
  }
  if (typeof value.partyJoinable === "boolean") result.partyJoinable = value.partyJoinable;
  return result;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function asObject(value: unknown): Record<string, unknown> {
  return isRecord(value) ? value : {};
}
