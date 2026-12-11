package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.common.QuickAccess;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.CraftRoll;
import kr.shkworld.shktown.core.workbench.Production;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import org.bukkit.Location;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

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

    WorkbenchSession(UUID playerId, WorkbenchConfig.Placed placed, ProfessionConfig profession, Location anchor,
                     WorkbenchView view, ProfessionalGrade grade) {
        this.playerId = playerId;
        this.placed = placed;
        this.profession = profession;
        this.anchor = anchor;
        this.view = view;
        this.grade = grade;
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

    public Location anchor() {
        return anchor;
    }

    public WorkbenchView view() {
        return view;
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

    long nextCycle() {
        return ++cycles;
    }

    /** 이 작업대에서 쓸 수 있는 레시피 (꺼진 레시피 제외). 해금 여부는 {@link #unlocked}. */
    public List<Recipe> recipes() {
        return profession.recipes().stream().filter(Recipe::enabled).filter(r -> placed.station().offers(r)).toList();
    }

    /**
     * 이 작업대에서 생산할 수 있는 자격이 있는가. 없으면 보기 전용이다 (레시피와 조건은 보이지만 모두 잠긴다).
     */
    public boolean usable() {
        return grade != null && placed.station().usableBy(grade.number());
    }

    public boolean unlocked(Recipe recipe) {
        return usable() && recipe.unlockedFor(grade.number());
    }

    public double successRate(Recipe recipe) {
        return CraftRoll.successRate(recipe, grade == null ? 0 : profession.bonus(grade), placed.station());
    }

    /** 이 작업대의 즐겨찾기·최근 사용. */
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
