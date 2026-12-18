package kr.shkworld.shktown.config.pawn;

import kr.shkworld.shktown.core.pawn.AppraisalRules;
import kr.shkworld.shktown.core.pawn.PawnRules;
import kr.shkworld.shktown.core.pawn.PawnRules.Appraisal;
import kr.shkworld.shktown.core.pawn.PawnRules.CashKind;
import kr.shkworld.shktown.core.pawn.PawnRules.Independent;
import kr.shkworld.shktown.core.pawn.PawnRules.Prize;
import kr.shkworld.shktown.core.pawn.PawnRules.Weighted;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** pawnshop.yml → {@link PawnRules}. 형식이 틀리면 {@link IllegalArgumentException} (전당포를 켜지 않는다). */
public final class PawnRulesLoader {
    private PawnRulesLoader() {}

    public static PawnRules load(ConfigurationSection yaml) {
        var prices = new LinkedHashMap<String, Long>();
        var priceSection = yaml.getConfigurationSection("prices");
        if (priceSection != null) {
            for (var item : priceSection.getKeys(false)) {
                prices.put(item, wholeNumber(priceSection.get(item), "prices." + item));
            }
        }
        var cash = new LinkedHashMap<String, CashKind>();
        var cashSection = yaml.getConfigurationSection("cash");
        if (cashSection != null) {
            for (var item : cashSection.getKeys(false)) {
                var kind = cashSection.getConfigurationSection(item);
                if (kind == null) {
                    throw new IllegalArgumentException("cash." + item + " 형식이 올바르지 않습니다.");
                }
                var principals = new ArrayList<Weighted<Long>>();
                for (var row : rows(kind.getMapList("principals"), "cash." + item + ".principals")) {
                    principals.add(new Weighted<>(wholeNumber(row.get("amount"), "cash." + item + " amount"),
                            percent(row.get("percent"), "cash." + item)));
                }
                cash.put(item, at("cash." + item, () -> new CashKind(principals,
                        (int) wholeNumber(kind.get("payout-percent"), "cash." + item + ".payout-percent"))));
            }
        }
        var appraisals = new LinkedHashMap<String, Appraisal>();
        var appraisalSection = yaml.getConfigurationSection("appraisals");
        if (appraisalSection != null) {
            for (var item : appraisalSection.getKeys(false)) {
                var section = appraisalSection.getConfigurationSection(item);
                if (section == null) {
                    throw new IllegalArgumentException("appraisals." + item + " 형식이 올바르지 않습니다.");
                }
                String path = "appraisals." + item;
                var independent = new ArrayList<Independent>();
                for (var row : section.getMapList("independent")) {
                    independent.add(at(path, () -> new Independent(text(row.get("item")), percent(row.get("percent"), path),
                            (int) wholeNumber(row.get("rolls"), path + " rolls"),
                            row.containsKey("amount") ? (int) wholeNumber(row.get("amount"), path + " amount") : 1)));
                }
                var table = new ArrayList<Weighted<Prize>>();
                for (var row : section.getMapList("table")) {
                    String prizeItem = text(row.get("item"));
                    double chance = percent(row.get("percent"), path);
                    Prize prize = "none".equals(prizeItem) ? null : at(path, () -> new Prize(prizeItem,
                            row.containsKey("amount") ? (int) wholeNumber(row.get("amount"), path + " amount") : 1));
                    table.add(new Weighted<>(prize, chance));
                }
                int draws = section.contains("draws") ? (int) wholeNumber(section.get("draws"), path + ".draws") : 0;
                appraisals.put(item, at(path, () -> new Appraisal(independent, draws, table)));
            }
        }
        return new PawnRules(prices, cash, appraisals);
    }

    /**
     * pawnshop.yml {@code appraisal} → {@link AppraisalRules}. 감정 대상은 보상표({@code appraisals})와 같아야 한다.
     * 형식이 틀리면 {@link IllegalArgumentException} (전당포를 켜지 않는다).
     */
    public static AppraisalRules loadAppraisal(ConfigurationSection yaml, PawnRules rules) {
        var section = yaml.getConfigurationSection("appraisal");
        if (section == null) {
            throw new IllegalArgumentException("appraisal 설정이 없습니다.");
        }
        var magnifier = text(section.get("magnifier-item"));
        if (magnifier == null || magnifier.isBlank()) {
            throw new IllegalArgumentException("appraisal.magnifier-item이 필요합니다.");
        }
        var shop = section.getConfigurationSection("magnifier-shop");
        if (shop == null) {
            throw new IllegalArgumentException("appraisal.magnifier-shop이 필요합니다.");
        }
        var bundle = at("appraisal.magnifier-shop", () -> new AppraisalRules.Bundle(
                (int) wholeNumber(shop.get("amount"), "appraisal.magnifier-shop.amount"),
                wholeNumber(shop.get("price"), "appraisal.magnifier-shop.price")));
        var odds = new LinkedHashMap<String, AppraisalRules.Odds>();
        var targets = section.getConfigurationSection("targets");
        if (targets != null) {
            for (var item : targets.getKeys(false)) {
                var row = targets.getConfigurationSection(item);
                String path = "appraisal.targets." + item;
                if (row == null) {
                    throw new IllegalArgumentException(path + " 형식이 올바르지 않습니다.");
                }
                odds.put(item, at(path, () -> new AppraisalRules.Odds(percent(row.get("success"), path + ".success"),
                        percent(row.get("destroy-target"), path + ".destroy-target"),
                        percent(row.get("destroy-magnifier"), path + ".destroy-magnifier"),
                        (int) wholeNumber(row.get("xp"), path + ".xp"))));
            }
        }
        var appraisal = at("appraisal", () -> new AppraisalRules(magnifier,
                wholeNumber(section.get("proxy-fee"), "appraisal.proxy-fee"),
                number(section.get("seconds"), "appraisal.seconds"),
                (int) wholeNumber(section.get("failure-xp"), "appraisal.failure-xp"), bundle, odds));
        appraisal.requireSameTargets(rules.appraisals());
        return appraisal;
    }

    private static List<Map<?, ?>> rows(List<Map<?, ?>> rows, String path) {
        if (rows.isEmpty()) {
            throw new IllegalArgumentException(path + " 가 비어 있습니다.");
        }
        return rows;
    }

    private static <T> T at(String path, java.util.function.Supplier<T> build) {
        try {
            return build.get();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(path + ": " + e.getMessage(), e);
        }
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    /** 정수(int·long)만. 소수·문자는 거부. */
    static long wholeNumber(Object value, String path) {
        if (value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        throw new IllegalArgumentException("정수가 필요합니다: " + path + " = " + value);
    }

    private static double number(Object value, String path) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        throw new IllegalArgumentException("숫자가 필요합니다: " + path + " = " + value);
    }

    static double percent(Object value, String path) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        throw new IllegalArgumentException("확률(숫자)이 필요합니다: " + path + " = " + value);
    }
}
