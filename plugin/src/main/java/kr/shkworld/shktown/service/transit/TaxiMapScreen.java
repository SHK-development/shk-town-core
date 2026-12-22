package kr.shkworld.shktown.service.transit;

import de.flyingfinger.glyphwork.api.Click;
import de.flyingfinger.glyphwork.api.DisplayMode;
import de.flyingfinger.glyphwork.api.Element;
import de.flyingfinger.glyphwork.api.Glyphwork;
import de.flyingfinger.glyphwork.api.Hitbox;
import de.flyingfinger.glyphwork.api.Image;
import de.flyingfinger.glyphwork.api.Label;
import de.flyingfinger.glyphwork.api.Panel;
import de.flyingfinger.glyphwork.api.Scene;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TaxiKind;
import kr.shkworld.shktown.core.transit.TaxiMap;
import kr.shkworld.shktown.core.transit.TaxiMapPlan;
import kr.shkworld.shktown.core.transit.TaxiMapPlan.Box;
import kr.shkworld.shktown.core.transit.TaxiMapPlan.Tab;
import kr.shkworld.shktown.core.transit.TaxiMenu;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMenu;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * 택시 약도 화면 (TRANSIT-REQ-071): 휴대폰에서 종류를 고른 뒤 섬 전체 → 구역 확대 → 요금 확인 → 결제 후 호출. 버스 정류장은 구역 없이 한 장에 나온다.
 *
 * <p>등록된 좌표로 표식을 놓아야 해서 메뉴 파일이 아니라 Glyphwork API로 만든다. 화면을 옮길 때마다 지금 위치·요금·잔액으로 새로
 * 그리고, 결제는 {@link TaxiDesk#confirm}이 화면에 보인 요금과 대조한 뒤에만 한다. 이 클래스는 Glyphwork가 켜져 있을 때만 읽는다.
 * 모든 메서드는 메인 스레드에서 부른다.
 */
public final class TaxiMapScreen {
    private static final int WIDTH = 248;
    private static final int HEIGHT = 232;
    private static final Box ISLAND_FRAME = new Box(8, 47, 122, 164);
    private static final Box WIDE_FRAME = new Box(8, 47, 232, 160);
    private static final Box SMALL_FRAME = new Box(66, 27, 116, 80);
    private static final int HERE_SIZE = 7;
    /** Glyphwork가 받는 가장 작은 클릭 영역. */
    private static final int MIN_HITBOX = 8;

    private static final String FONT = "vanilla";
    private static final String FONT_BOLD = "vanilla_bold";
    private static final String FONT_TITLE = "vanilla_title";

    private static final TextColor DARK = TextColor.color(0x2B1810);
    private static final TextColor SUB = TextColor.color(0x7A5640);
    private static final TextColor IVORY = TextColor.color(0xFFF1D8);
    private static final TextColor CHOSEN = TextColor.color(0xD7EBC8);
    private static final TextColor CHOSEN_TEXT = TextColor.color(0x2F6B30);
    private static final TextColor ON_BAND = TextColor.color(0xF3EBDC);
    private static final TextColor OFF = TextColor.color(0xE5D5BC);
    private static final TextColor OFF_TEXT = TextColor.color(0x6A573F);
    private static final TextColor OFF_MARK_TEXT = TextColor.color(0xEEEAE0);
    private static final TextColor ERROR = TextColor.color(0xB8434E);
    private static final TextColor ERROR_BACK = TextColor.color(0xF3D3CF);
    private static final TextColor WHITE = TextColor.color(0xFFFFFF);

    private final JavaPlugin plugin;
    private final TransitUse use;
    private final TaxiDesk desk;
    private final Messages messages;
    /** 그림을 확인한 설정. 설정을 다시 읽으면 다시 확인하고, 같은 경고는 설정마다 한 번만 남긴다. */
    private TransitConfig checked;
    private boolean imagesReady;
    private final Set<String> warned = new HashSet<>();

    /** 보고 있는 지도. 구역이 null이면 섬 전체다. */
    private record Spot(Tab tab, String zone) {
    }

    /** 화면 하나를 그리는 데 쓰는 지금의 값. */
    private record Now(TransitConfig config, TaxiMap map, TaxiKind kind, Station from, TaxiMenu.View view, TaxiMapPlan plan) {
        TaxiMenu.Status status() {
            return view.status(kind);
        }
    }

    public TaxiMapScreen(JavaPlugin plugin, TransitUse use, TaxiDesk desk, Messages messages) {
        this.plugin = plugin;
        this.use = use;
        this.desk = desk;
        this.messages = messages;
    }

    /** @return 약도로 보여 줄 수 없으면 false (설정·그림·화면 글꼴이 없거나 약도에 나오지 않는 목적지가 있음) */
    public boolean open(Player player) {
        try {
            var glyphwork = Glyphwork.get();
            if (!glyphwork.hasPack(player) || glyphwork.displayMode(player) == DisplayMode.PLAIN) {
                return false;
            }
            var now = look(player);
            now.ifPresent(value -> showMap(player, value, new Spot(Tab.BUILDING, null), null));
            return now.isPresent();
        } catch (RuntimeException | LinkageError e) {
            // Glyphwork 버전이 달라져도 택시는 목록 화면으로 계속 쓸 수 있어야 한다
            plugin.getLogger().log(Level.WARNING, "택시 약도를 열지 못해 목록 화면을 엽니다.", e);
            return false;
        }
    }

    private Optional<Now> look(Player player) {
        var config = use.config();
        var choice = desk.choice(player);
        var map = config.taxiMap().filter(value -> choice.isPresent() && value.island().equals(choice.get().from().island()));
        if (map.isEmpty() || !imagesReady(config, map.get())) {
            return Optional.empty();
        }
        var plan = TaxiMapPlan.of(map.get(), config.network(), choice.get().view().options(), text("hub"), text("rail"));
        var problem = plan.problem();
        problem.ifPresent(this::warn);
        return problem.isPresent() ? Optional.empty() : Optional.of(new Now(config, map.get(), choice.get().kind(),
                choice.get().from(), choice.get().view(), plan));
    }

    private boolean imagesReady(TransitConfig config, TaxiMap map) {
        if (checked != config) {
            checked = config;
            warned.clear();
            var folder = new File(plugin.getDataFolder().getParentFile(), "Glyphwork/images");
            var missing = map.images().stream().filter(image -> !new File(folder, image + ".png").isFile()).toList();
            imagesReady = missing.isEmpty();
            if (!imagesReady) {
                warn("그림이 없습니다 " + missing);
            }
        }
        return imagesReady;
    }

    private void warn(String problem) {
        if (warned.add(problem)) {
            plugin.getLogger().warning("택시 약도 대신 목록 화면을 엽니다: " + problem);
        }
    }

    // --- 화면 이동 ---

    /** 지금 값으로 다음 화면을 그린다. 부를 수 있는 자리를 벗어났거나 약도를 쓸 수 없게 됐으면 닫고 알린다. */
    private void go(Click click, Consumer<Now> next) {
        look(click.player()).ifPresentOrElse(next, () -> leave(click));
    }

    private void leave(Click click) {
        click.close();
        messages.send(click.player(), "taxi-map.away");
    }

    private void showMap(Player player, Now now, Spot spot, String notice) {
        var zone = spot.zone() == null ? Optional.<TaxiMap.Zone>empty() : now.map().zone(spot.zone());
        var canvas = new Canvas();
        if (spot.tab() == Tab.BUS) {
            canvas.head(text("title", "kind", kind(now)));
            sheet(canvas, now, spot, now.map().bus(), now.plan().marks(Tab.BUS));
            canvas.foot(notice(now, notice), now.map().busLegend());
        } else if (zone.isPresent()) {
            canvas.head(text("title-zone", "kind", kind(now), "zone", zone.get().name()));
            canvas.button(new Box(176, 5, 64, 16), text("whole-map"), IVORY, DARK, FONT, null,
                    click -> go(click, next -> showMap(click.player(), next, new Spot(spot.tab(), null), null)));
            sheet(canvas, now, spot, zone.get().sheet(), now.plan().marks(spot.tab(), zone.get()));
            canvas.foot(notice(now, notice), text("pick"));
        } else {
            canvas.head(text("title", "kind", kind(now)));
            island(canvas, now, spot.tab());
            canvas.foot(notice(now, notice), fareRule(now));
        }
        tabs(canvas, now, new Spot(spot.tab(), zone.map(TaxiMap.Zone::key).orElse(null)));
        canvas.open(player);
    }

    private void tabs(Canvas canvas, Now now, Spot spot) {
        var tabs = Tab.values();
        for (int i = 0; i < tabs.length; i++) {
            var tab = tabs[i];
            boolean chosen = tab == spot.tab();
            var label = text("tab." + tab.name().toLowerCase(Locale.ROOT), "count", now.plan().marks(tab).size());
            canvas.button(new Box(8 + 80 * i, 27, 72, 16), label, chosen ? CHOSEN : IVORY, chosen ? CHOSEN_TEXT : DARK,
                    chosen ? FONT_BOLD : FONT, null, click -> go(click, next -> showMap(click.player(), next,
                            new Spot(tab, tab == Tab.BUS ? null : spot.zone()), null)));
        }
    }

    /** 섬 전체: 구역마다 등록된 곳의 수를 보이고, 지도나 단추를 누르면 확대한다. */
    private void island(Canvas canvas, Now now, Tab tab) {
        var view = now.map().overview().view();
        canvas.image(ISLAND_FRAME.x(), ISLAND_FRAME.y(), now.map().overview().image());
        var zones = now.map().zones();
        for (int i = 0; i < zones.size(); i++) {
            var zone = zones.get(i);
            var count = now.plan().marks(tab, zone).size();
            var area = TaxiMapPlan.box(zone.range(), view, ISLAND_FRAME);
            Consumer<Click> zoom = click -> go(click, next -> showMap(click.player(), next, new Spot(tab, zone.key()), null));
            var tooltip = Component.text(text("zone-tooltip", "zone", zone.name()));
            if (count > 0) {
                var marker = tab == Tab.BUILDING ? now.map().markers().building() : now.map().markers().stand();
                canvas.mark(area.x() + area.width() / 2 - TaxiMapPlan.MARK_WIDTH / 2,
                        area.y() + area.height() / 2 - TaxiMapPlan.MARK_HEIGHT / 2, marker, String.valueOf(count), markText(tab));
            }
            if (area.width() >= MIN_HITBOX && area.height() >= MIN_HITBOX) {
                canvas.hit(area, tooltip, zoom);
            }
            var button = new Box(136 + 56 * (i % 2), 47 + 34 * (i / 2), 48, 32);
            canvas.panel(button, "button", IVORY);
            canvas.center(button.x(), button.y() + 6, button.width(), zone.name(), DARK, FONT_BOLD);
            canvas.center(button.x(), button.y() + 18, button.width(), text("zone-count", "count", count), SUB, FONT);
            canvas.hit(button, tooltip, zoom);
        }
        here(canvas, now, view, ISLAND_FRAME);
        canvas.center(136, 155, 104, text("guide-1"), ON_BAND, FONT);
        canvas.center(136, 167, 104, text("guide-2"), ON_BAND, FONT);
        canvas.image(156, 190, now.map().markers().here());
        canvas.left(167, 189, text("here"), ON_BAND, FONT);
    }

    /** 목적지를 고르는 지도 한 장. */
    private void sheet(Canvas canvas, Now now, Spot spot, TaxiMap.Sheet sheet, List<TaxiMapPlan.Mark> marks) {
        canvas.image(WIDE_FRAME.x(), WIDE_FRAME.y(), sheet.image());
        if (marks.isEmpty()) {
            canvas.center(WIDE_FRAME.x(), WIDE_FRAME.y() + WIDE_FRAME.height() / 2 - 4, WIDE_FRAME.width(), text("empty"), DARK, FONT_BOLD);
        }
        for (var placed : TaxiMapPlan.place(marks, sheet.view(), WIDE_FRAME)) {
            var mark = placed.mark();
            var blocked = blocked(now, mark);
            canvas.mark(placed.box().x(), placed.box().y(), blocked.isPresent() ? now.map().markers().off() : mark.image(),
                    mark.text(), blocked.isPresent() ? OFF_MARK_TEXT : markText(mark.tab()));
            canvas.hit(placed.box(), tooltip(now, mark, blocked), blocked.isPresent() ? null
                    : click -> go(click, next -> showConfirm(click.player(), next, mark.station().id(), spot, null)));
        }
        here(canvas, now, sheet.view(), WIDE_FRAME);
    }

    private void showConfirm(Player player, Now now, String destinationId, Spot back, String notice) {
        var found = now.plan().mark(destinationId).filter(mark -> now.view().options().get(mark.index()).fare().isPresent());
        if (found.isEmpty()) {
            showMap(player, now, back, text("gone"));
            return;
        }
        var mark = found.get();
        var option = now.view().options().get(mark.index());
        long fare = option.fare().getAsLong();
        var blocked = blocked(now, mark);
        var sheet = now.plan().sheet(mark);
        var canvas = new Canvas();
        canvas.head(text("title-confirm", "kind", kind(now)));
        canvas.image(SMALL_FRAME.x(), SMALL_FRAME.y(), sheet.small());
        for (var placed : TaxiMapPlan.place(List.of(mark), sheet.view(), SMALL_FRAME)) {
            canvas.mark(placed.box().x(), placed.box().y(), mark.image(), mark.text(), markText(mark.tab()));
        }
        here(canvas, now, sheet.view(), SMALL_FRAME);

        canvas.panel(new Box(8, 112, 232, 72), "slot", null);
        canvas.center(8, 119, 232, mark.station().name(), DARK, FONT_BOLD);
        int seconds = option.seconds().orElse(0);
        boolean enough = now.view().enough().test(mark.index());
        canvas.row(0, text("distance"), option.distance().isPresent() ? text("distance-value", "distance", distance(option.distance().getAsDouble())) : "", DARK);
        canvas.row(1, text("fare"), text("fare-value", "fare", won(fare)), enough ? DARK : ERROR);
        canvas.row(2, text("move"), text("move-value", "seconds", seconds), DARK);

        canvas.button(new Box(8, 188, 88, 24), text("again"), IVORY, DARK, FONT, null,
                click -> go(click, next -> showMap(click.player(), next, back, null)));
        var quote = new TaxiDesk.Quote(now.kind(), now.from().id(), mark.station().id(), fare);
        var guide = text("pay-guide", "wait", now.view().waitSeconds(), "seconds", seconds);
        canvas.button(new Box(104, 188, 136, 24), text("pay", "fare", won(fare)), blocked.isPresent() ? OFF : CHOSEN,
                blocked.isPresent() ? OFF_TEXT : CHOSEN_TEXT, FONT_BOLD, Component.text(blocked.orElse(guide)),
                blocked.isPresent() ? null : click -> pay(click, quote, back));
        canvas.foot(notice != null ? notice : blocked.orElse(null), guide);
        canvas.open(player);
    }

    private void pay(Click click, TaxiDesk.Quote quote, Spot back) {
        var player = click.player();
        switch (desk.confirm(player, quote)) {
            case CALLED, REFUSED -> click.close(); // 부른 뒤의 안내와 거절 이유는 채팅으로 이미 알렸다
            case AWAY -> leave(click);
            case GONE -> go(click, now -> showMap(player, now, back, text("gone")));
            case FARE_CHANGED -> go(click, now -> showConfirm(player, now, quote.toId(), back, text("fare-changed")));
            case NO_FUNDS, COOLDOWN, FULL -> go(click, now -> showConfirm(player, now, quote.toId(), back, null));
        }
    }

    // --- 값 ---

    /** 지금 이 목적지를 고를 수 없는 이유. */
    private Optional<String> blocked(Now now, TaxiMapPlan.Mark mark) {
        var unavailable = unavailable(now);
        if (unavailable.isPresent()) {
            return unavailable;
        }
        return now.view().enough().test(mark.index()) ? Optional.empty() : Optional.of(text("no-funds"));
    }

    /** 목적지와 상관없이 지금 이 종류를 부를 수 없는 이유. 그 밖의 이유는 부를 때 채팅으로 알린다. */
    private Optional<String> unavailable(Now now) {
        return switch (now.status().state()) {
            case COOLDOWN -> Optional.of(text("cooldown", "time", TransitMenu.duration(now.status().cooldown())));
            case FULL -> Optional.of(text("full"));
            default -> Optional.empty();
        };
    }

    /** 지도 아래에 안내 대신 보일 문구. 없으면 null. */
    private String notice(Now now, String notice) {
        return notice == null ? unavailable(now).orElse(null) : notice;
    }

    private String kind(Now now) {
        return text("kind." + now.kind().key());
    }

    private Component tooltip(Now now, TaxiMapPlan.Mark mark, Optional<String> blocked) {
        var option = now.view().options().get(mark.index());
        var lines = new ArrayList<String>();
        lines.add(mark.station().name());
        option.distance().ifPresent(distance -> lines.add(text("tooltip-distance", "distance", distance(distance))));
        option.fare().ifPresent(fare -> lines.add(text("tooltip-fare", "fare", won(fare))));
        blocked.ifPresent(lines::add);
        return Component.text(String.join("\n", lines));
    }

    private String fareRule(Now now) {
        var fare = now.config().taxi().plan(now.kind()).rates();
        return text("fare-rule", "base", won(fare.baseFare()), "per-block", fare.perBlock().stripTrailingZeros().toPlainString(),
                "seconds", now.view().waitSeconds());
    }

    private String text(String key, Object... placeholders) {
        return PlainTextComponentSerializer.plainText().serialize(messages.get("taxi-map." + key, placeholders));
    }

    private static String won(long amount) {
        return String.format(Locale.ROOT, "%,d", amount);
    }

    private static String distance(double blocks) {
        return won(Math.round(blocks));
    }

    private static TextColor markText(Tab tab) {
        return tab == Tab.STAND ? DARK : WHITE;
    }

    /** 택시를 부를 자리. 지도 밖이면 그리지 않는다. */
    private static void here(Canvas canvas, Now now, TaxiMap.Area view, Box frame) {
        if (view.contains(now.from().x(), now.from().z())) {
            var spot = TaxiMapPlan.centered(now.from().x(), now.from().z(), view, frame, HERE_SIZE, HERE_SIZE);
            canvas.image(spot.x(), spot.y(), now.map().markers().here());
        }
    }

    /** 화면 요소를 모은다. 클릭 영역은 그림과 글자에 가리지 않게 마지막에 더한다. */
    private final class Canvas {
        private final List<Element> drawn = new ArrayList<>();
        private final List<Element> hits = new ArrayList<>();

        void head(String title) {
            panel(new Box(0, 0, WIDTH, HEIGHT), "panel", null);
            image(6, 3, "shop/band_common");
            left(10, 5, title, DARK, FONT_TITLE);
        }

        /** @param notice 있으면 안내 대신 눈에 띄는 칸으로 보인다 */
        void foot(String notice, String guide) {
            if (notice != null) {
                panel(new Box(8, 213, 232, 16), "button", ERROR_BACK);
                center(8, 217, 232, notice, ERROR, FONT);
            } else if (!guide.isEmpty()) {
                center(8, 215, 232, guide, ON_BAND, FONT);
            }
        }

        void row(int index, String name, String value, TextColor color) {
            int y = 137 + 13 * index;
            left(40, y, name, SUB, FONT);
            drawn.add(label(80, y, value, color, FONT_BOLD).width(128).align(Label.Align.RIGHT));
        }

        void button(Box box, String text, TextColor face, TextColor color, String font, Component tooltip, Consumer<Click> onClick) {
            panel(box, "button", face);
            center(box.x(), box.y() + (box.height() - 8) / 2, box.width(), text, color, font);
            hit(box, tooltip, onClick);
        }

        void mark(int x, int y, String image, String text, TextColor color) {
            image(x, y, image);
            center(x, y + 1, TaxiMapPlan.MARK_WIDTH, text, color, FONT);
        }

        void panel(Box box, String frame, TextColor tint) {
            var panel = Panel.of(box.x(), box.y(), box.width(), box.height()).frame(frame);
            drawn.add(tint == null ? panel : panel.tint(tint));
        }

        void image(int x, int y, String image) {
            drawn.add(Image.of(x, y, image));
        }

        void left(int x, int y, String text, TextColor color, String font) {
            drawn.add(label(x, y, text, color, font));
        }

        void center(int x, int y, int width, String text, TextColor color, String font) {
            drawn.add(label(x, y, text, color, font).center(width));
        }

        /** @param onClick null이면 설명만 보인다 */
        void hit(Box box, Component tooltip, Consumer<Click> onClick) {
            var hitbox = Hitbox.of(box.x(), box.y(), box.width(), box.height());
            if (tooltip != null) {
                hitbox = hitbox.tooltip(tooltip);
            }
            hits.add(onClick == null ? hitbox : hitbox.onClick(onClick));
        }

        private Label label(int x, int y, String text, TextColor color, String font) {
            return Label.of(x, y, text).color(color).font(font).shadow(false);
        }

        void open(Player player) {
            Glyphwork.get().open(player, Scene.builder("shktown-taxi-map", WIDTH, HEIGHT).title(Component.text(" "))
                    .exitLabel(Component.text(text("close"))).font(FONT)
                    .add(drawn.toArray(Element[]::new)).add(hits.toArray(Element[]::new)).build());
        }
    }
}
