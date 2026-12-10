package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.CraftRoll;
import kr.shkworld.shktown.core.workbench.Production;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.core.workbench.WorkbenchStatus;
import org.bukkit.Location;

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

    public boolean unlocked(Recipe recipe) {
        return recipe.unlockedFor(grade.number());
    }

    public double successRate(Recipe recipe) {
        return CraftRoll.successRate(recipe, profession.bonus(grade), placed.station());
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
