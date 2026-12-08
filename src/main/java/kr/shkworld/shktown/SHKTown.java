package kr.shkworld.shktown;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import kr.shkworld.shktown.economy.journal.EconomySchema;
import kr.shkworld.shktown.economy.journal.EconomyTransactionRepository;
import kr.shkworld.shktown.economy.journal.InFlightTransactions;
import kr.shkworld.shktown.economy.payment.MeowEcoReceiptPayments;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import kr.shkworld.shktown.license.life.LifeLicenseSchema;
import kr.shkworld.shktown.license.life.TutorialLicenseGrantService;
import kr.shkworld.shktown.license.life.TutorialLicenseGrantSettings;
import kr.shkworld.shktown.license.professional.ProfessionalSlotSettings;
import kr.shkworld.shktown.license.promotion.PromotionService;
import kr.shkworld.shktown.gathering.GatheringController;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.UUID;
import java.util.logging.Level;

public class SHKTown extends JavaPlugin {
    private static final String TUTORIAL_GRANT_PATH = "license.life.tutorial-grant";
    private static final String PROFESSIONAL_SLOTS_PATH = "license.professional.slots";
    private HikariDataSource licenseDatabase;
    private TutorialLicenseGrantService tutorialGrants;
    private GatheringController gathering;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        try {
            var tutorialSection = requireSection(TUTORIAL_GRANT_PATH);
            var tutorialSettings =
                    TutorialLicenseGrantSettings.from(tutorialSection.getValues(false));

            var slotSection = requireSection(PROFESSIONAL_SLOTS_PATH);
            new ProfessionalSlotSettings(
                    requireInt(slotSection, "base"),
                    requireInt(slotSection, "maximum")
            );

            connectTutorialGrants(tutorialSettings);
        } catch (IllegalArgumentException e) {
            getLogger().severe("config.yml 설정 오류: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
        } catch (SQLException | IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "생활 라이센스 DB를 초기화하지 못했습니다.", e);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private void connectTutorialGrants(TutorialLicenseGrantSettings settings) throws SQLException, IOException {
        String jdbcUrl = getConfig().getString("database.jdbc-url", "").trim();
        if (jdbcUrl.isEmpty()) {
            getLogger().warning("database.jdbc-url 설정이 비어 있습니다. 튜토리얼 라이센스 지급을 시작하지 않습니다.");
            return;
        }

        var config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(getConfig().getString("database.username", ""));
        config.setPassword(getConfig().getString("database.password", ""));
        config.setConnectionTimeout(5_000);
        config.addDataSourceProperty("connectTimeout", 5_000);
        config.addDataSourceProperty("socketTimeout", 10_000);

        licenseDatabase = new HikariDataSource(config);
        LifeLicenseSchema.initialize(licenseDatabase);
        EconomySchema.initialize(licenseDatabase);
        var licenses = new LifeLicenseRepository();
        tutorialGrants = new TutorialLicenseGrantService(licenseDatabase, licenses, settings);
        var plugins = getServer().getPluginManager();
        if (plugins.isPluginEnabled("MythicMobs") && plugins.isPluginEnabled("CraftEngine")
                && plugins.isPluginEnabled("Vault")) {
            try {
                var currency = getConfig().getString("economy.currency", "").trim();
                if (currency.isEmpty()) {
                    throw new IllegalStateException("economy.currency 설정이 필요합니다.");
                }
                PromotionService promotions = null;
                if (plugins.isPluginEnabled("MeowEco")) {
                    var payments = MeowEcoReceiptPayments.fromServer();
                    if (payments.hasCurrency(currency)) {
                        promotions = new PromotionService(new EconomyTransactionRepository(), payments, licenses,
                                new InFlightTransactions(), Clock.systemUTC(), UUID::randomUUID);
                    } else {
                        // 없는 통화로 출금하면 모든 승급이 보류로 쌓인다. 승급만 막고 다른 기능은 유지한다.
                        getLogger().severe("economy.currency '" + currency
                                + "'가 MeowEco에 등록된 통화 ID와 정확히 일치하지 않습니다. 라이선스 승급을 막습니다.");
                    }
                } else {
                    getLogger().warning("MeowEco가 활성화되어 있지 않아 라이선스 승급을 막습니다.");
                }
                gathering = new GatheringController(this, licenseDatabase, licenses, promotions, currency);
            } catch (IOException | SQLException | RuntimeException e) {
                getLogger().log(Level.SEVERE, "생활 직업을 초기화하지 못했습니다.", e);
            }
        } else {
            getLogger().info("MythicMobs, CraftEngine, Vault가 모두 있어야 생활 직업을 시작합니다.");
        }
    }

    @Override
    public void onDisable() {
        tutorialGrants = null;
        if (gathering != null) {
            gathering.close();
            gathering = null;
        }
        if (licenseDatabase != null) {
            licenseDatabase.close();
            licenseDatabase = null;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equals("shktown-tutorial-complete")) {
            sender.sendMessage("생활 직업 기능이 활성화되어 있지 않습니다.");
            return true;
        }
        if (!(sender instanceof ConsoleCommandSender)) {
            sender.sendMessage("튜토리얼 완료 명령은 서버 콘솔에서만 실행할 수 있습니다.");
            return true;
        }
        if (args.length != 1) {
            return false;
        }

        UUID playerId;
        try {
            playerId = UUID.fromString(args[0]);
            if (!playerId.toString().equalsIgnoreCase(args[0])) {
                return false;
            }
        } catch (IllegalArgumentException e) {
            return false;
        }

        var grants = tutorialGrants;
        if (grants == null) {
            sender.sendMessage("생활 라이센스 DB가 연결되어 있지 않습니다.");
            return true;
        }

        var logger = getLogger();
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            try {
                grants.grantInitialLicense(playerId);
                logger.info("튜토리얼 생활 라이센스 지급 확인: " + playerId);
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "튜토리얼 생활 라이센스 지급 실패: " + playerId, e);
            }
        });
        return true;
    }

    private ConfigurationSection requireSection(String path) {
        var section = getConfig().getConfigurationSection(path);
        if (section == null) {
            throw new IllegalArgumentException(path + " 섹션이 필요합니다.");
        }
        return section;
    }

    private int requireInt(ConfigurationSection section, String key) {
        if (!section.isInt(key)) {
            throw new IllegalArgumentException(
                    section.getCurrentPath() + "." + key + "에는 정수가 필요합니다."
            );
        }
        return section.getInt(key);
    }
}
