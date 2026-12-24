package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.bank.BankCommands;
import kr.shkworld.shktown.core.bank.TransferRules;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.service.bank.BankTransfers;
import kr.shkworld.shktown.service.bank.MoneyLedger;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneId;
import java.util.logging.Level;

/**
 * 은행 (bank.md): 돈 이동 장부, 송금, 거래 내역, 폰 앱 값. 장부는 송금을 쓸 수 없어도(MeowEco 미검증) 연다:
 * 다른 Core 흐름이 장부를 쓰고 기타 입출금 감지도 한다.
 */
public final class BankBootstrap {
    /** 1일 한도·내역 시각 기준 (bank.md BANK-REQ-002). */
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private static final TransferRules DEFAULT_RULES = new TransferRules(1_000_000, 5_000_000, BigDecimal.ZERO, 0, 0);

    private final MoneyLedger ledger;
    private final BankTransfers transfers;

    private BankBootstrap(MoneyLedger ledger, BankTransfers transfers) {
        this.ledger = ledger;
        this.transfers = transfers;
    }

    /** 장부 테이블을 만들지 못하면 예외 (은행 전체를 끈다, 다른 기능은 그대로). */
    public static BankBootstrap start(JavaPlugin plugin, DataSource database, EconomyBootstrap economy,
                                      Messages messages, String currency, kr.shkworld.shktown.service.audit.AdminAudit audit,
                                      kr.shkworld.shktown.config.reload.LiveConfigs configs,
                                      kr.shkworld.shktown.integration.glyphwork.OpenScreen screen)
            throws IOException, SQLException {
        var storage = new BankStorage();
        storage.initialize(database);
        var ledger = new MoneyLedger(database, storage,
                task -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task), plugin.getLogger(),
                Clock.systemUTC());
        ledger.callbacksOn(task -> plugin.getServer().getScheduler().runTask(plugin, task));
        // 다른 Core 흐름이 장부를 쓰도록 등록한다 (Vault 직접 흐름은 서비스로, 작업 기록 흐름은 확정 훅으로).
        plugin.getServer().getServicesManager().register(kr.shkworld.shktown.service.bank.LedgerHook.class, ledger,
                plugin, org.bukkit.plugin.ServicePriority.Normal);
        economy.useLedger(ledger);
        var rules = rules(plugin.getConfig().getConfigurationSection("bank.transfer"), plugin);
        var service = economy.bankTransfers(storage, ledger, rules, ZONE);
        if (service == null) {
            plugin.getLogger().warning("검증된 MeowEco 영수증 결제가 없어 송금을 막습니다 (장부·거래 내역은 켭니다).");
        }
        var tasks = new PlayerTasks(plugin, database);
        BankTransfers transfers = null;
        if (service != null) {
            configs.registerKeys(yaml -> {
                var loaded = parse(yaml.getConfigurationSection("bank.transfer"));
                return kr.shkworld.shktown.config.reload.LiveConfigs.Change.of(() -> service.rules(loaded));
            }, "bank.transfer");
            transfers = new BankTransfers(plugin, database, tasks, storage, service, ledger, messages, currency, ZONE,
                    screen);
            transfers.enable();
            new BankCommands(plugin, database, storage, service, transfers, ledger, messages, audit).enable();
            warnHeld(plugin, database, storage);
        }
        return new BankBootstrap(ledger, transfers);
    }

    public MoneyLedger ledger() {
        return ledger;
    }

    /** 폰 앱 값. 송금이 꺼져 있으면 null. */
    public BankTransfers transfers() {
        return transfers;
    }

    /** 설정값(임시값, BANK-OPEN-001). 잘못되면 경고하고 기본 임시값을 쓴다. */
    static TransferRules rules(ConfigurationSection section, JavaPlugin plugin) {
        try {
            return parse(section);
        } catch (IllegalArgumentException e) {
            plugin.getLogger().severe("bank.transfer 설정이 올바르지 않아 기본 임시값(1회 1,000,000원, 1일 5,000,000원, 수수료 0%)을 씁니다: "
                    + e.getMessage());
            return DEFAULT_RULES;
        }
    }

    /** 잘못된 값이면 예외. */
    private static TransferRules parse(ConfigurationSection section) {
        if (section == null) {
            return DEFAULT_RULES;
        }
        return new TransferRules(section.getLong("max-per-transfer", DEFAULT_RULES.maxOnce()),
                section.getLong("max-per-day", DEFAULT_RULES.maxDay()),
                new BigDecimal(section.getString("fee-percent", "0")),
                section.getLong("fee-min", 0), section.getLong("fee-max", 0));
    }

    /** 시작 때 보류된 송금이 있으면 경고하고, 운영진이 접속할 때도 알린다 (PM 요청). */
    private static void warnHeld(JavaPlugin plugin, DataSource database, BankStorage storage) {
        plugin.getServer().getScheduler().runTaskLaterAsynchronously(plugin, () -> {
            int held;
            try (var c = database.getConnection()) {
                held = storage.countHeld(c);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "보류 송금 수를 읽지 못했습니다.", e);
                return;
            }
            if (held == 0) {
                return;
            }
            var text = "[SHK] 보류된 송금 " + held + "건이 있습니다. /shkbank pending으로 확인하고 MeowEco 기록을 본 뒤 /shkbank resolve로 해소하세요.";
            plugin.getLogger().warning(text);
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                plugin.getServer().getOnlinePlayers().stream().filter(p -> p.hasPermission(BankCommands.ADMIN))
                        .forEach(p -> p.sendMessage(text));
                plugin.getServer().getPluginManager().registerEvents(new Listener() {
                    @EventHandler
                    public void onJoin(PlayerJoinEvent event) {
                        Player player = event.getPlayer();
                        if (player.hasPermission(BankCommands.ADMIN)) {
                            player.sendMessage(text);
                        }
                    }
                }, plugin);
            });
        }, 200L);
    }
}
