package kr.shkworld.shktown.config.location;

import kr.shkworld.shktown.config.theft.TheftSiteList;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.location.LocationRegistry;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 작업대 blocks·절도 자판기 vending이 {@code {ref: <지점 id>}}를 블록 키로 푸는지, 좌표 문자열은 전과 같은지 (POL-111 임시 좌표 교체). */
class BlockListRefsTest {
    private final List<String> warnings = new ArrayList<>();
    private final LocationRefs refs = new LocationRefs(registry(), warnings::add);

    private static LocationRegistry registry() {
        return LocationRegistry.parse(Map.of("island1", "real_world"), Map.of(
                        "bench_a", Map.of("world", "island1", "x", 10.5, "y", 64, "z", 20.9),
                        "bench_a_2", Map.of("world", "island1", "x", 30, "y", 64, "z", 20),
                        "bench_neg", Map.of("world", "island1", "x", -0.5, "y", 64, "z", -3.2),
                        "vending_a", Map.of("world", "island1", "x", 5, "y", 70, "z", 6)),
                Map.of(), world -> world.equals("real_world"));
    }

    private static YamlConfiguration yaml(String text) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }

    private WorkbenchConfig workbench(String blocks) throws Exception {
        return WorkbenchConfig.load(yaml("""
                stations:
                  bench:
                    name: 작업대
                    profession: woodworking
                    blocks: %s
                """.formatted(blocks)), refs);
    }

    @Test
    void 작업대_ref는_좌표_문자열과_같은_블록_키가_된다() throws Exception {
        var config = workbench("[{ref: bench_a}, {ref: bench_neg}, 'real_world,10,64,20']");

        assertEquals(List.of("real_world,10,64,20", "real_world,30,64,20", "real_world,-1,64,-4"),
                config.station("bench").orElseThrow().blocks());
        assertEquals("bench", config.at(WorkbenchConfig.blockKey("real_world", 10, 64, 20)).orElseThrow().station().id());
        assertEquals(List.of(), warnings);
    }

    @Test
    void 번호를_붙인_작업대는_한_대씩_따로_센다() throws Exception {
        var bench = workbench("[{ref: bench_a}]").station("bench").orElseThrow();

        assertEquals("real_world,10,64,20", bench.benchAt("real_world", 10, 64, 20));
        assertEquals("real_world,30,64,20", bench.benchAt("real_world", 30, 64, 20));
        assertEquals("", bench.benchAt("real_world", 11, 64, 20), "작업대 블록이 아닌 자리");
        assertEquals(List.of(), warnings);
    }

    @Test
    void 작업대_없는_ref는_경고하고_그_항목만_건너뛴다() throws Exception {
        var config = workbench("[{ref: nope}, 'real_world, 1, 2, 3', {ref: bench_a}]");

        assertEquals(List.of("real_world,1,2,3", "real_world,10,64,20", "real_world,30,64,20"),
                config.station("bench").orElseThrow().blocks());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("workbench.yml stations.bench.blocks"), warnings.get(0));
        assertTrue(warnings.get(0).contains("nope"), warnings.get(0));
    }

    @Test
    void 작업대_빈_줄과_ref_없는_맵은_경고하고_그_항목만_건너뛴다() throws Exception {
        var config = workbench("[null, {x: 1}, 'real_world,1,2,3']");

        assertEquals(List.of("real_world,1,2,3"), config.station("bench").orElseThrow().blocks());
        assertEquals(2, warnings.size(), warnings.toString());
    }

    @Test
    void 작업대_좌표_문자열만_쓰면_레지스트리_없이도_전과_같다() throws Exception {
        var config = WorkbenchConfig.load(yaml("""
                stations:
                  bench:
                    name: 작업대
                    profession: woodworking
                    blocks: ['world, 1, 2, 3']
                """));

        assertEquals(List.of("world,1,2,3"), config.station("bench").orElseThrow().blocks());
    }

    @Test
    void 작업대_좌표_형식_오류는_전처럼_설정_오류다() {
        assertThrows(IllegalArgumentException.class, () -> workbench("['1,2,3']"));
    }

    @Test
    void 자판기_ref는_블록_키로_풀리고_없는_ref는_건너뛴다() {
        var list = TheftSiteList.parse(List.of("real_world,1,2,3", Map.of("ref", "vending_a"), Map.of("ref", "nope")), refs);

        assertEquals(List.of("real_world,1,2,3", "real_world,5,70,6"), List.copyOf(list.keys()));
        assertEquals(Map.of("real_world,5,70,6", "vending_a"), list.refKeys());
        assertEquals(List.of("vending_a", "nope"), list.refs());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("theft-sites.yml vending"), warnings.get(0));
    }

    @Test
    void 자판기_빈_ref는_경고하고_건너뛴다() {
        var list = TheftSiteList.parse(List.of(Map.of("ref", ""), "real_world,1,2,3"), refs);

        assertEquals(List.of("real_world,1,2,3"), List.copyOf(list.keys()));
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void 자판기_저장은_ref를_좌표로_바꾸거나_지우지_않는다() throws Exception {
        var list = TheftSiteList.parse(List.of("real_world,1,2,3", Map.of("ref", "vending_a"), Map.of("ref", "nope")), refs);
        var keys = new ArrayList<>(list.keys());
        keys.add("real_world,9,9,9"); // 명령으로 등록한 자판기

        var saved = new YamlConfiguration();
        saved.set("vending", TheftSiteList.toFile(keys, list.refKeys(), list.refs()));
        var reloaded = TheftSiteList.parse(yaml(saved.saveToString()).getList("vending", List.of()), refs);

        assertEquals(List.of("vending_a", "nope"), reloaded.refs());
        assertEquals(Map.of("real_world,5,70,6", "vending_a"), reloaded.refKeys());
        assertEquals(List.of("real_world,5,70,6", "real_world,1,2,3", "real_world,9,9,9"), List.copyOf(reloaded.keys()));
    }

    @Test
    void 자판기_좌표_문자열만_있으면_전과_같다() {
        var list = TheftSiteList.parse(List.of("w,1,2,3", "w,4,5,6"), LocationRefs.none());

        assertEquals(List.of("w,1,2,3", "w,4,5,6"), List.copyOf(list.keys()));
        assertEquals(List.of("w,1,2,3", "w,4,5,6"), TheftSiteList.toFile(list.keys(), list.refKeys(), list.refs()));
    }
}
