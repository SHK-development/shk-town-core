package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.common.QuickAccess;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.core.workbench.ClickCounter;
import kr.shkworld.shktown.core.workbench.CraftRoll;
import kr.shkworld.shktown.core.workbench.CycleResult;
import kr.shkworld.shktown.core.workbench.Production;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** 한 플레이어가 연 작업대 (메인 스레드 전용). */
public final class WorkbenchSession {
    private final UUID playerId;
    private final WorkbenchConfig.Placed placed;
    private final ProfessionConfig profession;
    private final Location anchor;
    private final WorkbenchView view;
    private final Production production = new Production();
    private ProfessionalGrade grade;
    private QuickAccess quick = QuickAccess.EMPTY;
    private long cycles;
    private boolean protect;
    /** 클릭 조리 작업대(도마·믹싱볼)의 클릭 상태. 시간제 작업대면 null. 세션이 사라지면 함께 사라져 이어받지 않는다. */
    private final ClickCounter clicks;
    private Supplier<WorkBuffs> work = () -> WorkBuffs.NONE;
    private long hudClock;
    /** 요리 조리대의 투입물 (재료·결과물 보관처). 없으면 플레이어 인벤토리를 쓴다. */
    private SlotStock stock;
    /** 방금 끝난 회차의 결과. 엔진이 잠시 뒤 비운다. */
    private CycleResult result;

    WorkbenchSession(UUID playerId, WorkbenchConfig.Placed placed, ProfessionConfig profession, Location anchor,
                     WorkbenchView view, ProfessionalGrade grade) {
        this.playerId = playerId;
        this.placed = placed;
        this.profession = profession;
        this.anchor = anchor;
        this.view = view;
        this.grade = grade;
        var station = placed.station();
        this.clicks = station.clickCooking() ? new ClickCounter(station.activeClicks(), station.clickGapTicks()) : null;
    }

    public UUID playerId() {
        return playerId;
    }

    public WorkbenchConfig.Placed placed() {
        return placed;
    }

    public ProfessionConfig profession() {
        return profession;
    }

    /** 이 작업대의 동작 이름 (제작, 가공, 제련, 재활용, 요리). 문구의 {@code <action>}에 넣는다. */
    public Component action(Messages messages) {
        return messages.get("workbench.action." + profession.license().getId());
    }

    public Location anchor() {
        return anchor;
    }

    public WorkbenchView view() {
        return view;
    }

    /** 이 작업대가 시간 대신 클릭 횟수로 조리하는가 (도마·믹싱볼). */
    public boolean clickCooking() {
        return clicks != null;
    }

    /** 클릭 상태. {@link #clickCooking()}일 때만 쓴다. */
    public ClickCounter clicks() {
        return clicks;
    }

    /** 클릭 조리 안내(액션바)를 다시 보낼 때가 되었는가: 호출할 때마다 세어 {@code every}번째마다 true. */
    boolean hudDue(int every) {
        return ++hudClock % every == 0;
    }

    /** 연결된 투입물. 없으면 null (플레이어 인벤토리를 쓴다). */
    SlotStock stock() {
        return stock;
    }

    void stock(SlotStock stock) {
        this.stock = stock;
    }

    /** 화면에 보일, 방금 끝난 회차의 결과. */
    public Optional<CycleResult> result() {
        return Optional.ofNullable(result);
    }

    void result(CycleResult result) {
        this.result = result;
    }

    public Production production() {
        return production;
    }

    public ProfessionalGrade grade() {
        return grade;
    }

    void grade(ProfessionalGrade grade) {
        this.grade = grade;
    }

    /** 도면 보호권 사용 토글 ([임시, CRAFT-OPEN-001 개발자 확인 대기]). 작업대를 닫으면 꺼진 상태로 돌아간다. */
    public boolean protect() {
        return protect;
    }

    boolean toggleProtect() {
        protect = !protect;
        return protect;
    }

    long nextCycle() {
        return ++cycles;
    }

    /** 이 작업대에서 쓸 수 있는 레시피 (꺼진 레시피 제외). 해금 여부는 {@link #unlocked}. */
    public List<Recipe> recipes() {
        return profession.recipes().stream().filter(Recipe::enabled).filter(r -> placed.station().offers(r)).toList();
    }

    /** 이 레시피를 만들 수 있는 등급인가. 작업대 이용 자격은 열 때 따로 확인한다. */
    public boolean unlocked(Recipe recipe) {
        return placed.station().usableBy(grade.number()) && recipe.unlockedFor(grade.number());
    }

    /** 이 작업대 직업의 판정에 쓸 버프를 읽는 창구. 부를 때마다 지금 값을 읽는다. */
    void work(Supplier<WorkBuffs> work) {
        this.work = work;
    }

    WorkBuffs work() {
        return work.get();
    }

    /** 이 레시피 1회 생산 틱 수. 현재 등급의 직업별 시간(요리 6.5초·6초)과 작업대 속도에 버프, 시간 배율을 차례로 반영한다. */
    public long cycleTicks(Recipe recipe) {
        int base = (int) Math.min(Integer.MAX_VALUE, placed.station().cycleTicks(profession.seconds(grade, recipe)));
        return TimeSettings.ticks(profession.license().getId(), work().ticks(base));
    }

    /** 보상표 판정에 더하는 %p (등급 보너스 + 작업대 보너스, 누적·중복 없음). */
    public double rewardBonus() {
        return profession.bonus(grade) + placed.station().successBonus();
    }

    /** 등급·작업대·버프를 더한 성공률(%). 화면에 보이는 값과 판정에 쓰는 값이 같다. */
    public double successRate(Recipe recipe) {
        return BuffMath.successRate(CraftRoll.successRate(recipe, profession.bonus(grade), placed.station()),
                work().value(WorkBuffs.Part.SUCCESS));
    }

    /** 이 작업대 유형의 즐겨찾기·최근 사용. */
    public QuickAccess quick() {
        return quick;
    }

    void quick(QuickAccess quick) {
        this.quick = quick;
    }

    /** 빠른 접근 칸 {@code size}개에 놓을 레시피 (즐겨찾기, 그다음 최근 사용. 이력이 없으면 등록 순서). */
    public List<Recipe> quickRecipes(int size) {
        var byId = new LinkedHashMap<String, Recipe>();
        recipes().forEach(r -> byId.put(r.id(), r));
        return quick.arrange(List.copyOf(byId.keySet()), size).stream().map(byId::get).toList();
    }

    public WorkbenchStatus status() {
        var station = placed.station();
        var recipe = production.recipe();
        double cycle = production.cycleTicks() / 20.0;
        return new WorkbenchStatus(station.id(), station.name(), recipe.map(Recipe::id).orElse(""),
                recipe.map(Recipe::name).orElse(""), production.state().name().toLowerCase(Locale.ROOT),
                production.progress(), production.elapsedTicks() / 20.0, cycle, production.produced(), production.failed(),
                recipe.map(this::successRate).orElse(0.0),
                production.state() == Production.State.STOPPED
                        ? production.reason().map(r -> r.name().toLowerCase(Locale.ROOT)).orElse("") : "",
                production.lastSuccess().map(s -> s ? "success" : "failure").orElse(""));
    }
}
