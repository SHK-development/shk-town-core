package kr.shkworld.shktown.runtimetests;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 네트워크 연결 없는 가짜 플레이어. 서버 내부 API(Mojang 매핑)로 접속시키고, 서버가 보낸 패킷은 메모리 채널에서 꺼내
 * 채팅·액션바·퇴장 문구만 기록한다. 실제 클라이언트가 아니므로 GUI·패킷 입력·시점 조작은 재현하지 못한다.
 * 모든 메서드는 메인 스레드에서 호출한다 ({@link #drain()} 포함).
 */
final class Bot {
    final String name;
    final UUID id;
    private final EmbeddedChannel channel = new EmbeddedChannel();
    private final ServerPlayer handle;
    /** 플레이어에게 간 글: 채팅, 화면의 안내 칸, 액션바([bar]). */
    final List<String> messages = new CopyOnWriteArrayList<>();
    /** 채팅 창에 실제로 온 글만. */
    final List<String> chat = new CopyOnWriteArrayList<>();
    private final List<String> onScreen = new CopyOnWriteArrayList<>();
    volatile String kickReason;
    /** 받은 대화창(Glyphwork 화면) 수. */
    volatile int dialogs;
    /** 화면에 떠 있는 대화창. 닫혔으면 null. */
    private volatile net.minecraft.server.dialog.Dialog dialog;
    private int dialogTick;
    /** 이번 틱에 새 대화창을 받기 전에 보던 것. 클라이언트는 같은 틱에 온 화면에는 아직 답할 수 없다. */
    private net.minecraft.server.dialog.Dialog seenDialog;

    private Bot(String name, UUID id, ServerPlayer handle) {
        this.name = name;
        this.id = id;
        this.handle = handle;
    }

    /** 오프라인 모드 UUID 규칙과 같은 UUID로 접속시킨다 (이름이 같으면 재접속해도 같은 플레이어). */
    static Bot join(String name, World world, org.bukkit.plugin.Plugin plugin, String... permissions) {
        var id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var server = ((CraftServer) Bukkit.getServer()).getServer();
        var level = ((CraftWorld) world).getHandle();
        var profile = new GameProfile(id, name);
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        // 실제 접속은 설정 단계(PrepareSpawnTask)에서 저장된 플레이어 데이터(인벤토리·위치)를 읽는다. 같은 일을 직접 한다.
        server.getPlayerList().loadPlayerData(new net.minecraft.server.players.NameAndId(profile)).ifPresent(tag ->
                player.load(net.minecraft.world.level.storage.TagValueInput.create(
                        net.minecraft.util.ProblemReporter.DISCARDING, server.registryAccess(), tag)));
        var bot = new Bot(name, id, player);
        for (var permission : permissions) {
            player.getBukkitEntity().addAttachment(plugin, permission, true);
        }
        var connection = new Connection(PacketFlow.SERVERBOUND);
        Connection.configureInMemoryPipeline(bot.channel.pipeline(), PacketFlow.SERVERBOUND);
        connection.configurePacketHandler(bot.channel.pipeline());
        // 인코더보다 앞(파이프라인 끝)에서 패킷 객체를 그대로 기록한다. 채널에 나가는 것은 직렬화된 바이트다.
        bot.channel.pipeline().addLast("s8_capture", new io.netty.channel.ChannelOutboundHandlerAdapter() {
            @Override
            public void write(io.netty.channel.ChannelHandlerContext ctx, Object msg, io.netty.channel.ChannelPromise promise) {
                bot.collect(msg);
                ctx.write(msg, promise);
            }
        });
        // channelActive가 채널을 연결하고 preparing을 해제해야 보낸 패킷이 대기열에 쌓이지 않고 채널로 나간다.
        try {
            connection.channelActive(bot.channel.pipeline().context("packet_handler"));
        } catch (Exception e) {
            throw new IllegalStateException("가짜 연결 활성화 실패", e);
        }
        // 실제 접속은 설정 단계가 끝날 때 송신 프로토콜을 게임 상태로 바꾼 뒤 placeNewPlayer를 호출한다 (ServerConfigurationPacketListenerImpl).
        connection.setupOutboundProtocol(net.minecraft.network.protocol.game.GameProtocols.CLIENTBOUND_TEMPLATE
                .bind(net.minecraft.network.RegistryFriendlyByteBuf.decorator(server.registryAccess())));
        server.getPlayerList().placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
        bot.drain();
        return bot;
    }

    Player player() {
        return handle.getBukkitEntity();
    }

    boolean online() {
        var player = Bukkit.getPlayer(id);
        return player != null && player.isOnline();
    }

    /** 손에 든 것으로 블록 윗면을 우클릭한다. PlayerInteractEvent와 블록의 바닐라 동작까지 서버의 실제 경로를 탄다(거리는 보지 않는다). */
    void useOn(org.bukkit.block.Block block) {
        var pos = new net.minecraft.core.BlockPos(block.getX(), block.getY(), block.getZ());
        handle.gameMode.useItemOn(handle, ((CraftWorld) block.getWorld()).getHandle(), handle.getMainHandItem(), InteractionHand.MAIN_HAND,
                new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos),
                        net.minecraft.core.Direction.UP, pos, false));
    }

    private org.bukkit.scheduler.BukkitTask using;
    private int useSequence;

    /**
     * 우클릭을 누르고 있는 클라이언트처럼 4틱마다 사용 패킷을 서버 패킷 처리기에 넣는다. PlayerInteractEvent까지 실제 경로를 탄다.
     * 메인 스레드에서 호출한다.
     */
    void startUsingMainHand() {
        ensureLoaded();
        stopUsing();
        var plugin = org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(Bot.class);
        using = org.bukkit.Bukkit.getScheduler().runTaskTimer(plugin, this::useMainHand, 0L, 4L);
    }

    /** 주손에 든 것을 한 번 쓴다. 메인 스레드에서 호출한다. */
    void useMainHand() {
        // 받은 시각은 패킷을 바이트에서 읽을 때만 채워진다. 그 값이 없으면 서버의 연타 제한에 걸리므로 직렬화를 한 번 거친다.
        var codec = net.minecraft.network.protocol.game.ServerboundUseItemPacket.STREAM_CODEC;
        var buffer = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        codec.encode(buffer, new net.minecraft.network.protocol.game.ServerboundUseItemPacket(InteractionHand.MAIN_HAND,
                ++useSequence, handle.getYRot(), handle.getXRot()));
        handle.connection.handleUseItem(codec.decode(buffer));
    }

    void stopUsing() {
        if (using != null) {
            using.cancel();
            using = null;
        }
        handle.stopUsingItem();
    }

    private boolean loaded;

    /**
     * 클라이언트가 보내는 이동 패킷(위치 변경)을 서버 패킷 처리기에 그대로 넣는다. PlayerMoveEvent·보정 텔레포트까지 실제 경로를 탄다.
     * 실제 키 입력·물리는 재현하지 못한다. 메인 스레드에서 호출한다.
     */
    void sendMove(double dx, double dz) {
        ensureLoaded();
        var pos = handle.position();
        handle.connection.handleMovePlayer(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.Pos(
                pos.x + dx, pos.y, pos.z + dz, true, false));
        endClientTick();
    }

    /** 높이와 착지 여부까지 정하는 이동 패킷 (점프 재현용). */
    void sendMove(double dx, double dy, double dz, boolean onGround) {
        ensureLoaded();
        var pos = handle.position();
        handle.connection.handleMovePlayer(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.Pos(
                pos.x + dx, pos.y + dy, pos.z + dz, onGround, false));
        endClientTick();
    }

    /** 클라이언트가 틱마다 끝에 보내는 패킷. 이것 없이 위치를 두 번 보내면 서버가 잘못된 이동으로 보고 내보낸다. */
    private void endClientTick() {
        handle.connection.handleClientTickEnd(net.minecraft.network.protocol.game.ServerboundClientTickEndPacket.INSTANCE);
    }

    /** 시점만 바꾸는 패킷. */
    void sendLook(float yaw, float pitch) {
        ensureLoaded();
        handle.connection.handleMovePlayer(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.Rot(
                yaw, pitch, true, false));
    }

    private void ensureLoaded() {
        if (!loaded) {
            handle.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
            loaded = true;
        }
        acknowledgeTeleport();
    }

    /**
     * 서버가 위치를 옮기면(접속·텔레포트) 실제 클라이언트가 확인 패킷을 돌려줄 때까지 이동 패킷은 무시된다.
     * 대기 중인 위치 동기화가 있으면 같은 번호·좌표로 확인해 준다.
     */
    void acknowledgeTeleport() {
        try {
            var listener = handle.connection;
            var awaiting = listener.getClass().getDeclaredField("awaitingPositionFromClient");
            awaiting.setAccessible(true);
            var position = (net.minecraft.world.phys.Vec3) awaiting.get(listener);
            if (position == null) {
                return;
            }
            var id = listener.getClass().getDeclaredField("awaitingTeleport");
            id.setAccessible(true);
            listener.handleAcceptTeleportPacket(new net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket(
                    id.getInt(listener), position.x, position.y, position.z, handle.getYRot(), handle.getXRot()));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("위치 동기화 확인 실패", e);
        }
    }

    /** 연결이 매 틱 하는 플레이어 틱. 물에 들어갔는지 같은 상태는 이때 갱신된다. */
    void tick() {
        ensureLoaded();
        handle.doTick();
    }

    /** 화면에 대화창이 떠 있는가. */
    boolean dialogOpen() {
        return dialog != null;
    }

    /**
     * 보고 있던 대화창에서 ESC를 누른다. 클라이언트처럼 그 대화창의 취소 동작을 서버에 보낸다. 이번 틱에 새 대화창이 왔으면
     * 서버의 다시 그리기와 엇갈린 것이라, 옛 대화창의 취소가 가고 새 대화창은 화면에 남는다.
     */
    void escape() {
        boolean crossed = dialogTick == Bukkit.getCurrentTick() && seenDialog != null;
        var closing = crossed ? seenDialog : dialog;
        if (!crossed) {
            dialog = null;
        }
        var click = closing.onCancel().flatMap(action -> action.createAction(java.util.Map.of())).orElseThrow();
        if (!(click instanceof net.minecraft.network.chat.ClickEvent.Custom custom)) {
            throw new IllegalStateException("서버로 보내는 취소 동작이 아닙니다: " + click);
        }
        send(custom);
    }

    /** 보고 있는 대화창에서 누를 수 있는 곳, 위에서 아래로. 여러 줄에 걸친 단추는 하나로 센다. 닫기 동작(ESC)은 빼고 센다. */
    List<net.minecraft.network.chat.ClickEvent.Custom> buttons() {
        var shown = dialogTick == Bukkit.getCurrentTick() && seenDialog != null ? seenDialog : dialog;
        var found = new java.util.LinkedHashSet<net.minecraft.network.chat.ClickEvent.Custom>();
        if (shown == null) {
            return List.of();
        }
        for (var body : shown.common().body()) {
            if (body instanceof net.minecraft.server.dialog.body.PlainMessage message) {
                message.contents().visit((style, text) -> {
                    if (style.getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.Custom custom) {
                        found.add(custom);
                    }
                    return java.util.Optional.empty();
                }, net.minecraft.network.chat.Style.EMPTY);
            }
        }
        if (shown instanceof net.minecraft.server.dialog.MultiActionDialog list) {
            list.actions().forEach(button -> button.action().flatMap(action -> action.createAction(java.util.Map.of())).ifPresent(click -> {
                if (click instanceof net.minecraft.network.chat.ClickEvent.Custom custom) {
                    found.add(custom);
                }
            }));
        }
        return List.copyOf(found);
    }

    /** 보고 있는 대화창의 입력 칸에 적고 첫 단추(확인)를 누른다. */
    void answer(String text) {
        var shown = dialog;
        var values = new java.util.HashMap<String, net.minecraft.server.dialog.action.Action.ValueGetter>();
        shown.common().inputs().forEach(input -> values.put(input.key(), net.minecraft.server.dialog.action.Action.ValueGetter.of(text)));
        var first = shown instanceof net.minecraft.server.dialog.SimpleDialog simple ? simple.mainActions().getFirst()
                : ((net.minecraft.server.dialog.MultiActionDialog) shown).actions().getFirst();
        dialog = null;
        send((net.minecraft.network.chat.ClickEvent.Custom) first.action().flatMap(action -> action.createAction(values)).orElseThrow());
    }

    void send(net.minecraft.network.chat.ClickEvent.Custom click) {
        handle.connection.handleCustomClickAction(
                new net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket(click.id(), click.payload()));
    }

    /** 매 틱 장비 칸의 변화를 살펴 장비 변경 이벤트를 낸다. 실제 접속은 연결이 플레이어를 틱하면서 하는 일이다. */
    void detectEquipment() {
        handle.detectEquipmentUpdates();
    }

    void quit() {
        if (online()) {
            var reason = net.minecraft.network.chat.Component.literal("S8 종료");
            handle.connection.disconnect(reason);
            // 가짜 연결은 서버 연결 목록에 없어 끊김 처리(퇴장 이벤트·저장·목록 제거)가 돌지 않는다. 실제 접속 종료와 같은 처리를 직접 부른다 (S16).
            if (online()) {
                handle.connection.onDisconnect(new net.minecraft.network.DisconnectionDetails(reason));
            }
        }
        drain();
    }

    /** 서버가 보낸 패킷에서 문구를 꺼낸다. 패킷을 계속 쌓아 두지 않도록 매 틱 호출한다. */
    void drain() {
        try {
            channel.runPendingTasks();
            channel.flushOutbound();
        } catch (Exception closed) {
            // 퇴장 등으로 채널이 닫혔다. 이미 쌓인 패킷은 아래에서 계속 읽는다.
        }
        Object message;
        while ((message = channel.readOutbound()) != null) {
            // 이미 s8_capture에서 기록했다. 직렬화된 바이트는 버린다.
            io.netty.util.ReferenceCountUtil.release(message);
        }
    }

    /** 이 플레이어에게 들린 소리 ID. */
    final List<String> sounds = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 이 플레이어에게 보인 피 효과의 조각 수. */
    final List<Integer> blood = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 서버가 클라이언트에 보낸 위치 교정 (x, y, z). 이것이 없으면 본인 화면에서는 움직인 자리에 그대로 있다. */
    final List<org.bukkit.util.Vector> corrections = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 받은 화면 가운데 제목과 부제목. */
    final List<String> titles = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 받은 폭죽 파티클 수 (내비 목적지 기둥). */
    final java.util.concurrent.atomic.AtomicInteger fireworks = new java.util.concurrent.atomic.AtomicInteger();
    private int read;
    private final java.util.Set<String> types = new java.util.TreeSet<>();

    /** 패킷 경로 진단: 읽은 패킷 수·종류, 채널·연결 상태, 연결 대기열 크기. */
    String diag() {
        String pending;
        try {
            var field = Connection.class.getDeclaredField("pendingActions");
            field.setAccessible(true);
            pending = String.valueOf(((java.util.Collection<?>) field.get(handle.connection.connection)).size());
        } catch (ReflectiveOperationException | RuntimeException e) {
            pending = "?" + e;
        }
        return "read=" + read + " open=" + channel.isOpen() + " connected=" + handle.connection.connection.isConnected()
                + " sameChannel=" + (handle.connection.connection.channel == channel) + " pending=" + pending
                + " kick=" + kickReason + " recent=" + recent;
    }

    private final java.util.ArrayDeque<String> recent = new java.util.ArrayDeque<>();

    private void collect(Object packet) {
        if (packet instanceof io.netty.buffer.ByteBuf) {
            return;
        }
        read++;
        recent.add(packet.getClass().getSimpleName());
        if (recent.size() > 14) {
            recent.removeFirst();
        }
        if (packet instanceof net.minecraft.network.protocol.common.ClientboundShowDialogPacket show) {
            dialogs++;
            if (dialogTick != Bukkit.getCurrentTick()) {
                seenDialog = dialog;
                dialogTick = Bukkit.getCurrentTick();
            }
            dialog = show.dialog().value();
        } else if (packet instanceof net.minecraft.network.protocol.common.ClientboundClearDialogPacket) {
            dialog = null;
        }
        if (types.size() < 40) {
            types.add(packet.getClass().getSimpleName());
        }
        switch (packet) {
            case ClientboundSystemChatPacket line -> {
                if (line.overlay()) {
                    messages.add("[bar] " + line.content().getString());
                } else {
                    chatted(line.content().getString());
                }
            }
            case ClientboundSetActionBarTextPacket bar -> messages.add("[bar] " + bar.text().getString());
            case net.minecraft.network.protocol.game.ClientboundSoundPacket sound ->
                    sounds.add(sound.getSound().value().location().toString());
            case net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket particle -> {
                if (particle.particle() instanceof net.minecraft.core.particles.BlockParticleOption block
                        && block.getState().is(net.minecraft.world.level.block.Blocks.REDSTONE_BLOCK)) {
                    blood.add(particle.count());
                }
                if (particle.particle().getType() == net.minecraft.core.particles.ParticleTypes.FIREWORK) {
                    fireworks.incrementAndGet();
                }
            }
            case net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket position -> {
                var at = position.change().position();
                corrections.add(new org.bukkit.util.Vector(at.x, at.y, at.z));
            }
            case net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket title -> titles.add(title.text().getString());
            case net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket title -> titles.add(title.text().getString());
            case ClientboundDisconnectPacket disconnect -> kickReason = disconnect.reason().getString();
            case BundlePacket<?> bundle -> bundle.subPackets().forEach(this::collect);
            default -> {
            }
        }
    }

    /** 안내를 채팅 대신 화면이 맡았다. {@link #messages}에는 함께 적고, 화면에 안 보여 뒤늦게 채팅으로 오면 겹쳐 적지 않는다. */
    void onScreen(String text) {
        messages.add(text);
        onScreen.add(text);
    }

    private void chatted(String text) {
        chat.add(text);
        if (!onScreen.remove(text)) {
            messages.add(text);
        }
    }

    /** 채팅과 화면에 온 안내를 모두 꺼낸다. */
    List<String> take() {
        var copy = new ArrayList<>(messages);
        messages.clear();
        chat.clear();
        onScreen.clear();
        return copy;
    }

    boolean saw(String fragment) {
        return messages.stream().anyMatch(line -> line.contains(fragment));
    }
}
