package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.location.Zone;

/** {@code transit.yml}의 {@code train.ticket}과 {@code train.line}. 필요한 지점을 등록하지 않은 역은 빠지고 한 줄로 알린다. */
final class TrainLineParser {
    private static final int MAX_SECONDS = 86_400;
    private static final long MAX_PRICE = 1_000_000_000L;

    private final LocationRegistry registry;
    private final List<String> warnings;

    private TrainLineParser(LocationRegistry registry, List<String> warnings) {
        this.registry = registry;
        this.warnings = warnings;
    }

    static TrainLine parse(Map<?, ?> train, LocationRegistry registry, List<String> warnings) {
        return new TrainLineParser(registry, warnings).line(train);
    }

    private TrainLine line(Map<?, ?> train) {
        var d = TrainLine.DEFAULT;
        var line = TransitConfig.section(train, "line", warnings);
        double radius = TransitConfig.size(line, "hall-radius", "train.line", 16, 1, 128, warnings);
        var ends = new ArrayList<TrainLine.End>();
        for (var entry : TransitConfig.list(line, "ends", "train.line.ends", warnings)) {
            if (entry instanceof Map<?, ?> map) {
                end(map, radius).filter(end -> ends.stream().noneMatch(known -> known.id().equals(end.id()))).ifPresent(ends::add);
            } else {
                warnings.add("train.line.ends: 항목마다 id와 지점이 필요합니다 (" + entry + ")");
            }
        }
        if (ends.size() > 2) {
            warnings.add("train.line.ends: 역은 두 곳입니다. 앞의 두 곳만 씁니다");
            ends.subList(2, ends.size()).clear();
        }
        return new TrainLine(ticket(TransitConfig.section(train, "ticket", warnings)),
                TransitConfig.menu(train, "train.", "cancel-menu", d.cancelMenu(), warnings),
                TransitConfig.whole(line, "interval-seconds", "train.line.", d.intervalSeconds(), 5, MAX_SECONDS, warnings),
                TransitConfig.whole(line, "cooldown-seconds", "train.line.", d.cooldownSeconds(), 0, MAX_SECONDS, warnings), ends);
    }

    private TrainLine.Ticket ticket(Map<?, ?> ticket) {
        var d = TrainLine.DEFAULT.ticket();
        var item = TransitConfig.text(ticket.get("item"));
        return new TrainLine.Ticket(item.isEmpty() ? d.item() : item,
                TransitConfig.whole(ticket, "price", "train.ticket.", (int) d.price(), 1, (int) MAX_PRICE, warnings),
                TransitConfig.size(ticket, "seller-range", "train.ticket", d.sellerRange(), 1, 64, warnings));
    }

    private Optional<TrainLine.End> end(Map<?, ?> map, double radius) {
        var id = TransitNetwork.key(TransitConfig.text(map.get("id")));
        if (!LocationRegistry.validId(id)) {
            warnings.add("train.line.ends: id는 영문 소문자·숫자·_·- 1~48자여야 합니다 (" + id + ")");
            return Optional.empty();
        }
        var name = TransitConfig.text(map.get("name"));
        var island = TransitConfig.text(map.get("island"));
        var missing = new ArrayList<String>();
        var gates = new ArrayList<Station>();
        var gateZones = new ArrayList<Zone>();
        for (var ref : map.get("gate") instanceof List<?> list ? list : List.of(TransitConfig.text(map.get("gate")))) {
            var zone = registry.zone(TransitConfig.text(ref));
            if (zone.isPresent()) {
                gateZones.add(zone.get());
            } else {
                point(ref, name, island, missing).ifPresent(gates::add);
            }
        }
        var hall = point(map.get("hall"), name, island, missing);
        var platform = point(map.get("platform"), name, island, missing);
        var optional = new ArrayList<String>();
        var arrive = point(map.get("arrive"), name, island, optional);
        var seller = point(map.get("seller"), name, island, optional);
        var sign = point(map.get("sign"), name, island, optional);
        var areaRef = TransitConfig.text(map.get("area"));
        var area = registry.zone(areaRef);
        if (area.isEmpty() && !areaRef.isEmpty()) {
            optional.add(areaRef);
        }
        var where = "train.line " + id;
        if (hall.isEmpty() || platform.isEmpty() || gates.isEmpty() && gateZones.isEmpty()) {
            missing.addAll(optional);
            warnings.add(where + ": 개찰구(gate)·대기 자리(hall)·승강장(platform)을 모두 등록해야 운행합니다"
                    + TransitConfig.unregistered(missing));
            return Optional.empty();
        }
        missing.addAll(optional);
        if (!missing.isEmpty()) {
            warnings.add(where + ": 운행하지만 등록하지 않은 지점이 있습니다" + TransitConfig.unregistered(missing));
        }
        return Optional.of(new TrainLine.End(id, name.isEmpty() ? id : name,
                island.isEmpty() ? registry.logicalWorld(hall.get().world()) : island, gates, gateZones, hall.get(), area, radius,
                platform.get(), arrive.orElse(platform.get()), seller, sign));
    }

    private Optional<Station> point(Object value, String name, String island, List<String> missing) {
        var ref = TransitConfig.text(value);
        if (ref.isEmpty()) {
            return Optional.empty();
        }
        var found = registry.point(ref).map(p -> new Station(TransitNetwork.key(p.id()), TransitMode.TRAIN, name, island, p.world(),
                p.x(), p.y(), p.z(), p.yaw(), p.pitch(), Optional.empty()));
        if (found.isEmpty()) {
            missing.add(ref);
        }
        return found;
    }
}
