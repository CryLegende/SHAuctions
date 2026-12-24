package org.Cry_Legende.sHAuctions;

import org.Cry_Legende.sHAuctions.command.AdminCommand;
import org.Cry_Legende.sHAuctions.command.AuctionCommand;
import org.Cry_Legende.sHAuctions.config.ConfigLoadException;
import org.Cry_Legende.sHAuctions.config.ConfigManager;
import org.Cry_Legende.sHAuctions.config.MenuConfigManager;
import org.Cry_Legende.sHAuctions.config.MessageManager;
import org.Cry_Legende.sHAuctions.database.DatabaseManager;
import org.Cry_Legende.sHAuctions.dialog.DialogListener;
import org.Cry_Legende.sHAuctions.dialog.DialogManager;
import org.Cry_Legende.sHAuctions.economy.EconomyProvider;
import org.Cry_Legende.sHAuctions.gui.AbstractMenu;
import org.Cry_Legende.sHAuctions.gui.GUIManager;
import org.Cry_Legende.sHAuctions.historique.HistoriqueVentes;
import org.Cry_Legende.sHAuctions.hook.PapiExpansion;
import org.Cry_Legende.sHAuctions.listener.ChatInputListener;
import org.Cry_Legende.sHAuctions.listener.InventoryClickListener;
import org.Cry_Legende.sHAuctions.listener.PlayerJoinListener;
import org.Cry_Legende.sHAuctions.listener.MenuRefreshListener;
import org.Cry_Legende.sHAuctions.manager.AuctionManager;
import org.Cry_Legende.sHAuctions.manager.ChatInputManager;
import org.Cry_Legende.sHAuctions.manager.PermissionManager;
import org.Cry_Legende.sHAuctions.manager.SharedFlows;
import org.Cry_Legende.sHAuctions.model.MenuDefinition;
import org.Cry_Legende.sHAuctions.network.LocalBus;
import org.Cry_Legende.sHAuctions.network.NetBus;
import org.Cry_Legende.sHAuctions.objet.MemeObjet;
import org.Cry_Legende.sHAuctions.recherche.RechercheObjets;
import org.Cry_Legende.sHAuctions.serverauction.ServerAuctionManager;
import org.Cry_Legende.sHAuctions.suivi.SuiviEncheres;
import org.Cry_Legende.sHAuctions.task.ExpirationTask;
import org.Cry_Legende.sHAuctions.task.RealTimeLoreUpdateTask;
import org.Cry_Legende.sHAuctions.util.Fils;
import org.Cry_Legende.sHAuctions.util.SerializationUtil;
import org.Cry_Legende.sHAuctions.vente.FenetreVente;

import org.Cry_Legende.socle.DialogBlindness;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Map;
import java.util.logging.Level;

public class SHAuctions extends JavaPlugin {

    private static SHAuctions instance;

    private ConfigManager configManager;
    private MenuConfigManager menuConfigManager;
    private MessageManager messageManager;
    private DatabaseManager databaseManager;
    private EconomyProvider economyProvider;
    private AuctionManager auctionManager;
    private GUIManager guiManager;
    private PermissionManager permissionManager;
    private ChatInputManager chatInputManager;
    private org.Cry_Legende.sHAuctions.wanted.WantedManager wantedManager;
    // null si l'API des dialogues est absente du serveur (saisie par chat uniquement)
    private DialogManager dialogManager;
    // Cécité du joueur tant qu'un dialogue du plugin est affiché
    private DialogBlindness blindness;
    private ExpirationTask expirationTask;
    private MenuRefreshListener menuRefreshListener;
    private RealTimeLoreUpdateTask realTimeLoreUpdateTask;
    // Flux de l'HDV : la base MariaDB décide
    private SharedFlows sharedFlows;
    // Enchères du serveur (planning, lots, règlement)
    private ServerAuctionManager serverAuctions;
    // Fil principal et fils des traitements de l'HDV (achats, mises, base)
    private Fils fils;
    // Recherche dans l'historique (recherche.yml), objets comparés pour les prix (objets.yml), ventes passées en mémoire
    private RechercheObjets rechercheObjets;
    private MemeObjet memeObjet;
    private HistoriqueVentes historique;
    private FenetreVente fenetreVente;
    // Enchères suivies : message avant leur fin
    private SuiviEncheres suivis;
    // Retire les placeholders de PlaceholderAPI ; null sans lui
    private Runnable papi;

    @Override
    public void onEnable() {
        instance = this;
        // Premier chargement à chaud : Paper n'enregistre pas les permissions de plugin.yml, les joueurs seraient refusés
        PluginManager permissions = getServer().getPluginManager();
        for (Permission permission : getPluginMeta().getPermissions()) {
            if (permissions.getPermission(permission.getName()) == null) {
                permissions.addPermission(permission);
            }
        }
        fils = new Fils(this);
        SerializationUtil.init(getLogger());

        if (!loadConfigurations()) {
            getLogger().severe("Critical error: Failed to load configurations. Disabling plugin.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        blindness = new DialogBlindness(this, configManager.getBoolean("dialogues.aveugler-pendant-dialogues", true));

        economyProvider = new EconomyProvider(this);
        if (!economyProvider.setupEconomy()) {
            if (configManager.getBoolean("economy.use_vault", true)) {
                getLogger().severe("Vault not found or no economy plugin detected, but 'economy.use_vault' is true.");
                getLogger().severe("SHAuctions requires an economy plugin to function fully.");
                getLogger().warning("Plugin will run with limited (or no) economic functionality.");
            } else {
                getLogger().info("Vault economy integration is disabled in config.yml.");
            }
        } else {
        }

        databaseManager = new DatabaseManager(this);
        NetBus bus = new LocalBus();
        String section = "base-de-donnees.";
        String password = configManager.getString(section + "mot-de-passe", "");
        if ("CHANGE_ME".equals(password)) {
            getLogger().severe(section + "mot-de-passe n'est pas renseigné dans config.yml : HDV désactivé sur ce serveur.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        // Une seule fois, au démarrage : ensuite plus rien ne touche la base depuis le fil principal
        if (!databaseManager.initialize(
            configManager.getString(section + "url", ""),
            configManager.getString(section + "utilisateur", ""),
            password,
            Math.max(500, configManager.getInt(section + "delai-ms", 3000)),
            bus.serverName())) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        rechercheObjets = new RechercheObjets(this);
        memeObjet = new MemeObjet(this);
        historique = new HistoriqueVentes(databaseManager.getSoldItemDAO(), rechercheObjets::moteur, rechercheObjets::document,
            memeObjet::cle, getLogger());
        suivis = new SuiviEncheres(this);
        fenetreVente = new FenetreVente(this);

        permissionManager = new PermissionManager(this);
        guiManager = new GUIManager(this);
        chatInputManager = new ChatInputManager(configManager);
        auctionManager = new AuctionManager(this);
        wantedManager = new org.Cry_Legende.sHAuctions.wanted.WantedManager(this);
        serverAuctions = new ServerAuctionManager(this);
        // C'est la base qui décide (le bus est local)
        sharedFlows = new SharedFlows(this, auctionManager, bus, databaseManager.getSharedAuctions(), "shauctions");
        auctionManager.setShared(sharedFlows);

        try {
            if (getCommand("hdv") != null) {
                getCommand("hdv").setExecutor(new AuctionCommand(this));
            } else {
                getLogger().severe("Command 'hdv' is not defined in plugin.yml! Command will not be registered.");
            }
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "Failed to register command 'hdv'.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (getCommand("shauctions") != null) {
            AdminCommand admin = new AdminCommand(this);
            getCommand("shauctions").setExecutor(admin);
            getCommand("shauctions").setTabCompleter(admin);
        } else {
            getLogger().severe("Command 'shauctions' is not defined in plugin.yml! Admin command will not be registered.");
        }

        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(new InventoryClickListener(this), this);
        pm.registerEvents(new PlayerJoinListener(this), this);
        pm.registerEvents(new ChatInputListener(this), this);
        registerDialogs(pm);
        menuRefreshListener = new MenuRefreshListener(this);
        pm.registerEvents(menuRefreshListener, this);
        sharedFlows.enable();
        fils.demarrer();
        suivis.demarrer();
        fils.flux(() -> {
            historique.actualiser();
            if (rechercheObjets.mettreAJour()) {
                historique.oublier();
                historique.actualiser();
            }
        });

        scheduleExpirationTask();
        serverAuctions.enable();

        realTimeLoreUpdateTask = new RealTimeLoreUpdateTask(this);
        // Rafraîchissement du lore toutes les 2s (40 ticks) : le temps restant en secondes reste
        // lisible tout en divisant par 2 la charge par rapport à 20 ticks.
        realTimeLoreUpdateTask.runTaskTimer(this, 40L, 40L);

        if (pm.isPluginEnabled("PlaceholderAPI")) {
            try {
                papi = PapiExpansion.enable(this);
            } catch (RuntimeException | LinkageError e) {
                getLogger().log(Level.WARNING, "PlaceholderAPI : placeholder %shauctions_absence% indisponible.", e);
            }
        }
    }

    @Override
    public void onDisable() {
        if (papi != null) {
            try {
                papi.run();
            } catch (RuntimeException | LinkageError e) {
                // PlaceholderAPI déjà parti : ses placeholders aussi
            }
            papi = null;
        }
        if (dialogManager != null) {
            dialogManager.shutdown();
        }
        if (blindness != null) {
            blindness.shutdown();
        }
        if (expirationTask != null) {
            expirationTask.cancel();
            expirationTask = null;
        }
        if (realTimeLoreUpdateTask != null && !realTimeLoreUpdateTask.isCancelled()) {
            realTimeLoreUpdateTask.cancel();
        }
        if (guiManager != null) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder(false);
                if (holder instanceof AbstractMenu openMenu && openMenu.getPluginReference() == this) {
                    player.closeInventory();
                }
            }
            guiManager.getOpenMenus().clear();
        }
        // Achats, mises, règlements en cours : ils vont au bout avant que la base ne ferme
        if (fils != null) {
            fils.arreter();
        }
        if (serverAuctions != null) {
            serverAuctions.disable();
        }
        if (sharedFlows != null) {
            sharedFlows.disable();
            sharedFlows = null;
        }
        if (databaseManager != null) {
            databaseManager.close();
        }
        instance = null;
    }

    /**
     * Lance (ou relance) la tâche des échéances : chaque seconde, elle regarde en mémoire si une annonce est arrivée à sa
     * fin (rien d'autre), et le règlement se fait hors du fil principal. Un passage complet (purge des vieux invendus
     * compris) a lieu au moins toutes les {@code tasks.expiration_check_interval_seconds}.
     */
    private void scheduleExpirationTask() {
        if (expirationTask != null) {
            expirationTask.cancel();
            expirationTask = null;
        }
        long interval = configManager.getLong("tasks.expiration_check_interval_seconds", 300);
        if (interval <= 0) {
            getLogger().warning("tasks.expiration_check_interval_seconds nul ou négatif : les échéances ne seront pas réglées.");
            return;
        }
        expirationTask = new ExpirationTask(this, interval);
        expirationTask.runTaskTimer(this, 20L * 10, 20L);
    }

    /**
     * Recharge config.yml, messages.yml, recherche.yml, objets.yml et les menus. Chaque fichier est lu dans un objet à part : au premier fichier
     * illisible rien n'est remplacé et l'expéditeur reçoit le nom du fichier et l'erreur. Les données (base, ventes,
     * invendus, recherches) ne sont jamais touchées.
     *
     * @return vrai si tout a été rechargé
     */
    public boolean reloadAll(CommandSender sender) {
        long start = System.currentTimeMillis();
        YamlConfiguration newConfig;
        YamlConfiguration newMessages;
        YamlConfiguration newSearch;
        MemeObjet.Regles newRules;
        Map<String, MenuDefinition> newMenus;
        try {
            newConfig = configManager.read();
            newMessages = messageManager.read();
            newSearch = rechercheObjets.lire();
            newRules = memeObjet.lire();
            newMenus = menuConfigManager.readMenusStrict();
        } catch (ConfigLoadException e) {
            getLogger().severe("Reload annulé : " + e.getFile() + " illisible (" + e.getMessage() + "). Configuration précédente conservée.");
            messageManager.sendMessage(sender, "reload_file_error",
                Map.of("file", e.getFile(), "error", e.getMessage()));
            return false;
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "Reload annulé : erreur inattendue. Configuration précédente conservée.", e);
            messageManager.sendMessage(sender, "reload_failure");
            return false;
        }
        configManager.apply(newConfig);
        blindness.setEnabled(configManager.getBoolean("dialogues.aveugler-pendant-dialogues", true));
        messageManager.apply(newMessages);
        menuConfigManager.apply(newMenus);
        rechercheObjets.regler(newSearch);
        memeObjet.regler(newRules);
        fils.flux(() -> {
            historique.oublier();
            historique.actualiser();
        });
        scheduleExpirationTask();
        serverAuctions.onReload();
        long duration = System.currentTimeMillis() - start;
        messageManager.sendMessage(sender, "reload_success", Map.of("duration", String.valueOf(duration)));
        messageManager.sendMessage(sender, "reload_restart_note");
        getLogger().info("Configuration reloaded by " + sender.getName() + " in " + duration + "ms.");
        return true;
    }

    /**
     * Vrai si ce serveur règle les échéances.
     */
    public boolean isExpiryOwner() {
        return sharedFlows == null || sharedFlows.isExpiryOwner();
    }

    /**
     * Saisie par dialogue natif (1.21.6+). Si l'API des dialogues n'existe pas sur ce serveur, le plugin garde la saisie
     * par chat : un dialogue n'est jamais indispensable.
     */
    private void registerDialogs(PluginManager pm) {
        try {
            DialogManager manager = new DialogManager(this);
            pm.registerEvents(new DialogListener(this, manager), this);
            dialogManager = manager;
            getLogger().info("Saisie par dialogue prête (clients 1.21.6 et plus ; actif: "
                + configManager.getBoolean("dialogues.actif", true) + ").");
        } catch (RuntimeException | LinkageError e) {
            dialogManager = null;
            getLogger().log(Level.WARNING, "API des dialogues indisponible : saisie par chat uniquement.", e);
        }
    }

    private boolean loadConfigurations() {
        try {
            configManager = new ConfigManager(this);
            configManager.load();
            menuConfigManager = new MenuConfigManager(this);
            menuConfigManager.loadMenus();
            messageManager = new MessageManager(this);
            messageManager.loadMessages();
            return true;
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "An unexpected error occurred while loading configurations", e);
            return false;
        }
    }

    public static SHAuctions getInstance() {
        return instance;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public MenuConfigManager getMenuConfigManager() {
        return menuConfigManager;
    }

    public MessageManager getMessageManager() {
        return messageManager;
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    public EconomyProvider getEconomyProvider() {
        return economyProvider;
    }

    public AuctionManager getAuctionManager() {
        return auctionManager;
    }

    public GUIManager getGuiManager() {
        return guiManager;
    }

    public PermissionManager getPermissionManager() {
        return permissionManager;
    }

    /** Onglet « Recherches » de l'HDV. */
    public org.Cry_Legende.sHAuctions.wanted.WantedManager getWantedManager() {
        return wantedManager;
    }

    /** Enchères du serveur. */
    public ServerAuctionManager getServerAuctions() {
        return serverAuctions;
    }

    /** Quand deux objets se comparent au même prix (objets.yml). */
    public MemeObjet getMemeObjet() {
        return memeObjet;
    }

    /** Ventes passées : recherche et derniers prix. */
    public HistoriqueVentes getHistorique() {
        return historique;
    }

    /** Fenêtre de mise en vente. */
    public FenetreVente getFenetreVente() {
        return fenetreVente;
    }

    /** Enchères suivies par les joueurs. */
    public SuiviEncheres getSuivis() {
        return suivis;
    }

    /** Flux de l'HDV (achats, mises, annulations, échéances). */
    public SharedFlows getSharedFlows() {
        return sharedFlows;
    }

    public MenuRefreshListener getMenuRefreshListener() {
        return menuRefreshListener;
    }

    /** Fil principal et fils des traitements de l'HDV. */
    public Fils getFils() {
        return fils;
    }

    public ChatInputManager getChatInputManager() {
        return chatInputManager;
    }

    /**
     * Gestionnaire de saisie par dialogue, ou null si l'API des dialogues est indisponible.
     */
    public DialogManager getDialogManager() {
        return dialogManager;
    }

    /**
     * Affichage et fermeture des dialogues, avec la cécité du joueur pendant qu'ils sont à l'écran.
     */
    public DialogBlindness getBlindness() {
        return blindness;
    }
}
