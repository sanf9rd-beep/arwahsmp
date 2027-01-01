package id.tridente;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Vector;

import net.kyori.adventure.text.format.TextColor;
import java.io.File;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class TridenteSoul extends JavaPlugin implements Listener {

    enum Soul {
        DETERMINATION("Determination", 5, 600, Color.RED, '\uE001'),
        BRAVERY("Bravery", 11, 45, Color.ORANGE, '\uE002'),
        JUSTICE("Justice", 11, 45, Color.YELLOW, '\uE003'),
        KINDNESS("Kindness", 11, 60, Color.LIME, '\uE004'),
        PATIENCE("Patience", 11, 60, Color.AQUA, '\uE005'),
        INTEGRITY("Integrity", 11, 30, Color.BLUE, '\uE006'),
        PERSEVERANCE("Perseverance", 11, 60, Color.PURPLE, '\uE007'),
        HOPE("Hope", 10, 60, Color.fromRGB(240, 214, 140), '\uE008'),
        EMPATHY("Empathy", 10, 45, Color.fromRGB(232, 82, 150), '\uE009'),
        SACRIFICE("Sacrifice", 9, 60, Color.fromRGB(160, 96, 48), '\uE00A'),
        MONSTER("Monster", 0, 0, Color.fromRGB(245, 245, 250), '\uE00B'); // khusus event

        final String title; final int weight, cooldown; final Color color; final char glyph;
        Soul(String t, int w, int cd, Color c, char g) { title = t; weight = w; cooldown = cd; color = c; glyph = g; }
    }

    private static final Soul[] ROLLABLE = Arrays.stream(Soul.values()).filter(x -> x.weight > 0).toArray(Soul[]::new);
    private File file;
    private FileConfiguration data;
    private NamespacedKey itemKey;
    private final Map<UUID, Long> sneakSince = new HashMap<>();
    private final Map<UUID, Location> lastSeen = new HashMap<>();
    private final Map<String, Long> killTimes = new HashMap<>();
    private final Set<Block> webs = new HashSet<>();
    private final Set<UUID> rolling = new HashSet<>();

    @Override
    public void onEnable() {
        getDataFolder().mkdirs();
        file = new File(getDataFolder(), "data.yml");
        File old = new File(getDataFolder().getParentFile(), "TridenteSoul/data.yml");
        if (!file.exists() && old.exists()) {
            try { java.nio.file.Files.copy(old.toPath(), file.toPath()); }
            catch (java.io.IOException ex) { getLogger().severe("Data lama gagal disalin: " + ex.getMessage()); }
        }
        var yaml = new org.bukkit.configuration.file.YamlConfiguration();
        if (file.exists()) {
            try {
                yaml.load(file);
            } catch (Exception ex) { // jangan pernah menimpa data yang gagal dibaca
                getLogger().severe("data.yml rusak, plugin dimatikan supaya data tidak tertimpa: " + ex.getMessage());
                getLogger().severe("Pulihkan dari folder plugins/ArwahSMP/backup lalu restart.");
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
            backup();
        }
        data = yaml;
        itemKey = new NamespacedKey("tridentesoul", "item"); // item lama tetap dikenali
        addRecipes();
        addWeapons();
        addUpgrades();
        getConfig().addDefault("hancurkan-blok", true);
        getConfig().addDefault("monster-hancurkan-blok", true);
        getConfig().addDefault("enhance-jeda-detik", 3600);
        getConfig().addDefault("menit-mercy-otomatis", 180);
        getConfig().options().copyDefaults(true);
        saveConfig();
        Bukkit.getScheduler().runTaskTimer(this, this::hud, 4, 4);
        Bukkit.getScheduler().runTaskTimer(this, this::downTick, 2, 2);
        Bukkit.getScheduler().runTaskTimer(this, this::aura, 3, 3);
        Bukkit.getScheduler().runTaskTimer(this, this::upgradeTick, 20, 20);
        Bukkit.getScheduler().runTaskTimer(this, this::noShield, 1, 1);
        Bukkit.getScheduler().runTaskTimer(this, this::deliver, 20, 20);
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::passives, 20, 20);
        Bukkit.getScheduler().runTaskTimer(this, this::mercyTick, 1200, 1200);
        Bukkit.getScheduler().runTaskTimer(this, this::save, 6000, 6000);
        Bukkit.getOnlinePlayers().forEach(this::refresh);
    }

    @Override
    public void onDisable() {
        if (data == null) return;
        new ArrayList<>(orbit.keySet()).forEach(this::clearOrbit);
        new ArrayList<>(enhanced.keySet()).forEach(u -> { Player p = Bukkit.getPlayer(u); if (p != null) endEnhance(p); });
        for (Player o : Bukkit.getOnlinePlayers()) if (inRouteMenu(o)) o.closeInventory(); // item menu tidak boleh bisa diambil
        for (Player o : Bukkit.getOnlinePlayers()) if (cinema.contains(o.getUniqueId())) restoreCinema(o);
        new ArrayList<>(stunned.keySet()).forEach(u -> { Player p = Bukkit.getPlayer(u); if (p != null) unstun(p); });
        rolling.forEach(u -> { Player p = Bukkit.getPlayer(u); if (p != null) land(p); });
        new ArrayList<>(flightGiven).forEach(u -> { Player p = Bukkit.getPlayer(u); if (p != null) land(p); });
        new ArrayList<>(downed.keySet()).forEach(u -> { Player p = Bukkit.getPlayer(u); if (p != null) standUp(p); });
        webs.forEach(b -> { if (b.getType() == Material.COBWEB) b.setType(Material.AIR); });
        save();
    }

    private void backup() { // salinan tiap server menyala, simpan 10 terbaru
        try {
            File dir = new File(getDataFolder(), "backup");
            dir.mkdirs();
            String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            java.nio.file.Files.copy(file.toPath(), new File(dir, "data-" + stamp + ".yml").toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            File[] old = dir.listFiles((d, n) -> n.startsWith("data-"));
            if (old != null && old.length > 10) {
                Arrays.sort(old);
                for (int i = 0; i < old.length - 10; i++) old[i].delete();
            }
        } catch (java.io.IOException ex) { getLogger().warning("Backup gagal: " + ex.getMessage()); }
    }

    private void save() {
        if (data == null) return; // data gagal dimuat
        try { data.save(file); } catch (Exception e) { getLogger().severe("Gagal menyimpan: " + e.getMessage()); }
    }

    // ---------- data ----------
    private String path(Player p, String k) { return p.getUniqueId() + "." + k; }
    private int num(Player p, String k) { return data.getInt(path(p, k)); }
    private void set(Player p, String k, Object v) { data.set(path(p, k), v); }
    private Soul soul(Player p) {
        String s = data.getString(path(p, "soul"));
        if (s == null) return null;
        return Soul.valueOf(s.equals("FREEDOM") ? "EMPATHY" : s.equals("FEAR") ? "SACRIFICE" : s);
    }
    private boolean active(Player p) { return soul(p) != null && num(p, "cracks") < 3; }
    private boolean awakened(Player p) { return data.getBoolean(path(p, "awakened")); }
    private boolean friend(Player owner, Player other) {
        String team = teamOf(owner);
        return (team != null && team.equals(teamOf(other)))
                || data.getStringList(path(owner, "friends")).contains(other.getUniqueId().toString());
    }
    private long left(Player p, String k) {
        return Math.max(0, (data.getLong(path(p, "cd." + k)) - System.currentTimeMillis() + 999) / 1000);
    }
    private void cooldown(Player p, String k, int seconds) {
        set(p, "cd." + k, System.currentTimeMillis() + seconds * 1000L);
    }
    private int reduced(Player p, int seconds) {
        double each = route(p).equals("pacifist") ? 0.08 : route(p).equals("genocide") ? 0.03 : 0.05;
        double base = route(p).equals("pacifist") ? 0.75 : 1; // pacifist: cooldown -25% sejak awal
        return (int) (seconds * base * (1 - each * num(p, "mercy")));
    }
    private double power(Player p) {
        double each = route(p).equals("genocide") ? 0.08 : route(p).equals("pacifist") ? 0.03 : 0.05;
        double base = route(p).equals("genocide") ? 1.25 : 1; // genocide: damage skill +25% sejak awal
        return base * (1 + each * num(p, "lv"));
    }

    // ---------- items ----------
    // urutan ini harus sama dengan yang dipakai membuat pack 1.20
    private static final List<String> LEGACY = legacyIds();
    private static List<String> legacyIds() {
        List<String> ids = new ArrayList<>(List.of("soul_fragment", "soul_heart", "soul_ore", "determination_sword", "bravery_axe",
                "justice_spear", "kindness_bloom", "patience_bow", "integrity_mace", "perseverance_crossbow", "hope_blade",
                "empathy_blade", "sacrifice_oath"));
        String[] souls = {"determination", "bravery", "justice", "kindness", "patience", "integrity", "perseverance", "hope", "empathy", "sacrifice"};
        for (String so : souls) ids.add("pure_soul_" + so);
        for (String so : souls) ids.add("orb_" + so);
        for (String so : souls) for (int i = 0; i < 7; i++) ids.add("slash_" + so + "_" + i);
        ids.addAll(List.of("route_pacifist", "route_normal", "route_genocide")); // selalu tambah di paling akhir
        ids.addAll(List.of("asgore_trident", "undyne_spear", "kris_shield", "justice_hammer"));
        for (String so : new String[]{"asgore", "undyne"}) for (int i = 0; i < 7; i++) ids.add("slash_" + so + "_" + i);
        return ids;
    }

    private void legacy(ItemMeta m, String id) {
        int n = LEGACY.indexOf(id);
        if (n >= 0) m.setCustomModelData(7300 + n);
    }

    private ItemStack item(String id, Material base, String name) {
        ItemStack it = new ItemStack(base);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text(name, NamedTextColor.LIGHT_PURPLE));
        m.setItemModel(new NamespacedKey("tridente", id));
        legacy(m, id);
        m.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, id);
        it.setItemMeta(m);
        return it;
    }
    private ItemStack fragment() { return item("soul_fragment", Material.PRISMARINE_CRYSTALS, "Soul Fragment"); }
    private boolean addHeart(Player p) { // setengah hati, maksimal 20 hati
        if (soul(p) == null) { msg(p, "Kamu belum punya jiwa."); return false; }
        if (num(p, "lost") <= -20) { msg(p, "Hatimu sudah maksimal (20 hati)."); return false; }
        set(p, "lost", num(p, "lost") - 1);
        refresh(p);
        p.playSound(p, Sound.ENTITY_PLAYER_LEVELUP, 1, 1.4f);
        msg(p, "+ setengah hati. Max HP sekarang " + (20 - num(p, "lost")) / 2.0 + " hati.");
        return true;
    }

    @EventHandler // Soul Heart tetap bisa dipakai saat membidik mob atau pemain
    public void heartOnEntity(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        if (e.getHand() != EquipmentSlot.HAND || p.isSneaking() || downed.containsKey(p.getUniqueId())
                || !"soul_heart".equals(id(held))) return;
        e.setCancelled(true);
        if (!addHeart(p)) return;
        held.setAmount(held.getAmount() - 1);
        save();
    }

    private ItemStack soulHeart() { return item("soul_heart", Material.NAUTILUS_SHELL, "Soul Heart"); }
    private ItemStack core() { return item("awakening_core", Material.HEART_OF_THE_SEA, "Awakening Core"); }
    private String id(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
    }

    private void addRecipes() {
        ShapedRecipe f = new ShapedRecipe(new NamespacedKey(this, "soul_fragment"), fragment());
        f.shape("DGD", "GEG", "DGD");
        f.setIngredient('D', Material.DIAMOND);
        f.setIngredient('G', Material.GOLD_BLOCK);
        f.setIngredient('E', Material.ECHO_SHARD);
        Bukkit.addRecipe(f);
        ShapedRecipe h = new ShapedRecipe(new NamespacedKey(this, "soul_heart"), soulHeart());
        h.shape("DGD", "GFG", "DGD");
        h.setIngredient('D', Material.DIAMOND);
        h.setIngredient('G', Material.GOLDEN_APPLE);
        h.setIngredient('F', Material.PRISMARINE_CRYSTALS);
        Bukkit.addRecipe(h);
    }

    @EventHandler
    public void craft(PrepareItemCraftEvent e) {
        Recipe r = e.getRecipe();
        if (r == null) return;
        boolean ours = r instanceof Keyed k && k.getKey().getNamespace().equals(new NamespacedKey(this, "x").getNamespace());
        if (!ours) {
            for (ItemStack it : e.getInventory().getMatrix())
                if (id(it) != null) { e.getInventory().setResult(null); return; }
        } else if (Arrays.stream(e.getInventory().getMatrix()).anyMatch(it -> it != null
                && it.getType() == Material.PRISMARINE_CRYSTALS && !"soul_fragment".equals(id(it)))) {
            e.getInventory().setResult(null); // prismarine biasa bukan Soul Fragment
        } else if (isUpgrade(id(r.getResult()))) {
            upgrade(e, id(r.getResult()));
        } else if (isWeapon(id(r.getResult()))) {
            Player p = (Player) e.getView().getPlayer();
            e.getInventory().setResult(WEAPONS.stream()
                    .filter(w -> w.soul() == soul(p) && w.soul() != Soul.MONSTER) // senjata monster hanya dari /soul give
                    .findFirst().map(this::weaponItem).map(it -> bind(it, p.getUniqueId())).orElse(null));
        } else if (id(r.getResult()) != null && id(r.getResult()).equals("awakening_core")
                && e.getView().getPlayer() instanceof Player p && num(p, "lv") < 5 && num(p, "mercy") < 5) {
            e.getInventory().setResult(null);
        }
    }

    @EventHandler
    public void use(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !e.getAction().isRightClick()) return;
        Player sn = e.getPlayer();
        if (stunned.containsKey(sn.getUniqueId())) {
            if (e.getItem() == null || e.getItem().getType() != Material.SHIELD) e.setCancelled(true); // shield boleh menangkis
            return;
        }
        String id = id(e.getItem());
        if (id == null || id.equals("soul_ore")) return; // blok ore harus bisa dipasang
        if (id.equals("hope_blade")) return; // crossbow: isi dan tembak seperti biasa
        if (id.equals("kris_shield")) return; // tangkisan bawaan shield
        if (id.equals("justice_hammer")) {
            if (!sn.isSneaking() && e.getClickedBlock() != null && e.getClickedBlock().getType().isInteractable()) return;
            e.setCancelled(true);
            hammerSlam(sn);
            return;
        }
        if (id.equals("patience_bow")) { drawStart.put(sn.getUniqueId(), System.currentTimeMillis()); return; }
        Player p = e.getPlayer();
        if (!p.isSneaking() && e.getClickedBlock() != null
                && e.getClickedBlock().getType().isInteractable()) return; // peti, pintu, dll tetap bisa dibuka
        e.setCancelled(true);
        if (soul(p) == null || downed.containsKey(p.getUniqueId())) return;
        if (p.isSneaking() && soul(p) == Soul.MONSTER && (id.equals("asgore_trident") || id.equals("undyne_spear"))) {
            if (active(p)) monsterCast(p, id, 3); else msg(p, "Jiwamu retak.");
            return;
        }
        if (isWeapon(id) && !id.equals("kindness_bloom")) { slashSkill(p, id); return; }
        if (id.equals("kindness_bloom") && !downed.containsKey(p.getUniqueId())) { bloom(p, p.getTargetEntity(10) instanceof Player t ? t : p); return; }
        if (id.equals("soul_fragment") && num(p, "cracks") > 0) {
            set(p, "cracks", num(p, "cracks") - 1);
            refresh(p);
            msg(p, "Retakan diperbaiki. Sisa: " + num(p, "cracks"));
        } else if (id.equals("soul_heart")) {
            if (!addHeart(p)) return;
        } else if (id.startsWith("pure_soul_") && !awakened(p)) {
            Soul so = soul(p);
            if (so == Soul.MONSTER) { msg(p, "Monster Soul tidak bisa awakening."); return; }
            set(p, "awakened", true);
            Bukkit.broadcast(gradient("✦ " + p.getName() + " telah membangkitkan jiwa " + so.title + "! ✦", so.color));
            soulSfx(p, so);
            magicCircle(p.getLocation(), so.color);
            refreshWeapons(p);
            msg(p, "Jiwamu BANGKIT!");
            p.playSound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1, 1);
        } else return;
        e.getItem().setAmount(e.getItem().getAmount() - 1);
        save();
    }

    // ---------- senjata ----------
    private record Weapon(Soul soul, String id, Material base, String name, String info) { }
    private static final List<Weapon> WEAPONS = List.of(
            new Weapon(Soul.DETERMINATION, "determination_sword", Material.NETHERITE_SWORD, "Crimson Resolve", "+2 damage, +4 saat HP 3 hati ke bawah."),
            new Weapon(Soul.BRAVERY, "bravery_axe", Material.NETHERITE_SWORD, "Lion's Roar", "+20% damage saat HP di bawah separuh."),
            new Weapon(Soul.JUSTICE, "justice_spear", Material.NETHERITE_SWORD, "Golden Verdict", "+3 damage ke pemain ber-LV, musuh menyala."),
            new Weapon(Soul.KINDNESS, "kindness_bloom", Material.NETHERITE_SWORD, "Evergreen Grace", "Klik kanan: heal diri 2 hati, atau pemain yang dibidik 3 hati."),
            new Weapon(Soul.PATIENCE, "patience_bow", Material.BOW, "Glacier Whisper", "Panah tarik penuh: +3 damage dan membekukan."),
            new Weapon(Soul.INTEGRITY, "integrity_mace", Material.NETHERITE_SWORD, "Azure Oath", "+3 damage saat menyerang sambil jatuh."),
            new Weapon(Soul.PERSEVERANCE, "perseverance_crossbow", Material.NETHERITE_SWORD, "Violet Fang", "Serangan memperlambat musuh 3 detik."),
            new Weapon(Soul.HOPE, "hope_blade", Material.CROSSBOW, "Dawnbringer", "Panah cahaya: +7 damage, meledak, dan musuh menyala."),
            new Weapon(Soul.EMPATHY, "empathy_blade", Material.NETHERITE_SWORD, "Heartstring Wand", "+2 damage saat ada teman di dekatmu."),
            new Weapon(Soul.SACRIFICE, "sacrifice_oath", Material.MACE, "Martyr's Mace", "+4 damage saat HP 5 hati ke bawah."),
            new Weapon(Soul.MONSTER, "asgore_trident", Material.NETHERITE_SWORD, "Asgore's Trident", "+6 damage, musuh terbakar."),
            new Weapon(Soul.MONSTER, "undyne_spear", Material.NETHERITE_SWORD, "Spear of Justice", "+5 damage, musuh menyala."));

    private ItemStack weaponItem(Weapon w) {
        ItemStack it = item(w.id(), w.base(), w.name());
        dress(it, w);
        return it;
    }

    private Component gradient(String text, Color c) { // warna jiwa memudar ke putih
        var out = Component.text();
        for (int i = 0; i < text.length(); i++) {
            double t = text.length() < 2 ? 0 : 0.75 * i / (text.length() - 1);
            out.append(Component.text(String.valueOf(text.charAt(i)), net.kyori.adventure.text.format.TextColor.color(
                    (int) (c.getRed() + (255 - c.getRed()) * t), (int) (c.getGreen() + (255 - c.getGreen()) * t),
                    (int) (c.getBlue() + (255 - c.getBlue()) * t))));
        }
        return out.decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false).build();
    }

    private Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false);
    }

    private String skillName(Soul so) {
        return switch (so) {
            case DETERMINATION -> "Creation Split";
            case BRAVERY -> "Ground Breaker";
            case JUSTICE -> "Judgment Line";
            case KINDNESS -> "Royal Bloom";
            case PATIENCE -> "Frost Volley";
            case INTEGRITY -> "Rune Circle";
            case HOPE -> "Daybreak";
            case EMPATHY -> "Soul Link";
            case MONSTER -> "-";
            case SACRIFICE -> "Blood Price";
            case PERSEVERANCE -> "Twin Fang";
        };
    }

    // nama gradasi dan deskripsi; enchant tidak ikut berubah
    private void dress(ItemStack it, Weapon w) {
        Soul so = w.soul();
        String[] info = switch (so) {
            case DETERMINATION -> new String[]{"Katana bagi jiwa yang menolak tumbang.", "Klik kanan: membelah tanah 16 blok.", "Jeda 45 detik."};
            case BRAVERY -> new String[]{"Kapak bagi jiwa yang maju paling depan.", "Klik kanan: loncat lalu hantam tanah.", "Jeda 18 detik."};
            case JUSTICE -> new String[]{"Pedang penjaga bagi jiwa yang adil.", "Klik kanan: tebasan jauh, musuh menyala.", "Jeda 16 detik."};
            case KINDNESS -> new String[]{"Tongkat kerajaan bagi jiwa yang baik hati.", "Klik kanan: heal teman, lukai musuh sekitar.", "Jeda 15 detik."};
            case PATIENCE -> new String[]{"Busur beku bagi jiwa yang sabar.", "Klik kiri: 5 panah es (jeda 18 detik).", "Tahan tarikan 2,5 detik: Frozen Shot."};
            case INTEGRITY -> new String[]{"Pedang rune bagi jiwa yang teguh.", "Klik kanan: tiga denyut rune di sekeliling.", "Jeda 22 detik."};
            case HOPE -> new String[]{"Crossbow fajar bagi jiwa yang penuh harapan.", "Klik kiri: sinar cahaya menembus tembok.", "Jeda 18 detik. Klik kanan: isi dan tembak."};
            case EMPATHY -> new String[]{"Tongkat penghubung bagi jiwa yang penuh empati.", "Klik kanan teman: pulihkan dan beri perisai.", "Klik kanan ke musuh: serap darahnya. Jeda 16 detik."};
            case MONSTER -> new String[]{"Jiwa monster.", "Tidak punya skill.", ""};
            case SACRIFICE -> new String[]{"Gada sumpah bagi jiwa yang rela berkorban.", "Klik kanan: bayar 2 hati, loncat dan hantam.", "Jeda 20 detik."};
            case PERSEVERANCE -> new String[]{"Taring kembar bagi jiwa yang gigih.", "Klik kanan: terjang dan tarik musuh.", "Jeda 16 detik."};
        };
        ItemMeta m = it.getItemMeta();
        Color tint = tint(w.id(), so);
        if (so == Soul.MONSTER) info = w.id().equals("asgore_trident")
                ? new String[]{"Trisula merah milik sang raja monster.", "Klik kanan: King's Judgment, semua tunduk.", "Jeda 30 detik."}
                : new String[]{"Tombak emas sang pahlawan dari bawah tanah.", "Klik kanan: Spear Rain, hujan tombak.", "Jeda 14 detik."};
        m.displayName(gradient("✦ " + w.name() + " ✦", tint));
        List<Component> lore = new ArrayList<>();
        lore.add(gradient("Jiwa " + so.title, tint));
        lore.add(line(info[0], NamedTextColor.GRAY));
        lore.add(Component.empty());
        lore.add(gradient("Skill: " + (so == Soul.MONSTER ? monsterSkill(w.id(), 1) : skillName(so)), tint));
        lore.add(line(info[1], NamedTextColor.WHITE));
        lore.add(line(info[2], NamedTextColor.WHITE));
        lore.add(Component.empty());
        lore.add(line("Pasif: " + w.info(), NamedTextColor.GOLD));
        lore.add(line("Saat dipegang: " + (so != Soul.MONSTER ? holdText(so) : w.id().equals("asgore_trident")
                ? "Strength II, Resistance, Fire Resistance" : "Speed II, Strength"), NamedTextColor.AQUA));
        lore.add(line(so == Soul.MONSTER ? "Shift + F sambil dipegang: " + monsterSkill(w.id(), 2) : "Skill jiwa: tangan kosong + Shift + F", NamedTextColor.DARK_GRAY));
        if (so == Soul.MONSTER) {
            lore.add(line("Shift + klik kanan: " + monsterSkill(w.id(), 3), NamedTextColor.DARK_GRAY));
            lore.add(line("F tanpa Shift (ultimate): " + monsterSkill(w.id(), 4), NamedTextColor.DARK_GRAY));
            lore.add(line("Shift 3x cepat: Enhance (2 menit, jeda 1 jam)", NamedTextColor.DARK_GRAY));
        }
        lore.add(line(so == Soul.MONSTER ? "Tidak bisa rusak. Senjata limited, tidak bisa di-craft." : "Tidak bisa rusak. Hanya bisa dibuat sekali.", NamedTextColor.DARK_GRAY));
        m.lore(lore);
        m.setUnbreakable(true);
        it.setItemMeta(m);
    }

    @EventHandler public void stampOld(PlayerJoinEvent e) {
        for (var inv : List.of(e.getPlayer().getInventory(), e.getPlayer().getEnderChest()))
            for (ItemStack it : inv.getContents()) {
                String id = id(it);
                if (id == null) continue;
                ItemMeta m = it.getItemMeta();
                legacy(m, id);
                it.setItemMeta(m);
            }
    }

    @EventHandler public void renameOld(PlayerJoinEvent e) { // senjata lama ikut diperbarui
        for (ItemStack it : e.getPlayer().getInventory().getContents()) {
            String id = id(it);
            WEAPONS.stream().filter(w -> w.id().equals(id)).findFirst().ifPresent(w -> {
                dress(it, w);
                if (ownerOf(it) == null && w.soul() == soul(e.getPlayer())) bind(it, e.getPlayer().getUniqueId());
                if (awakened(e.getPlayer()) && w.soul() == soul(e.getPlayer())) crown(it, w);
            });
        }
    }

    // Satu resep untuk semua jiwa; hasilnya diganti sesuai jiwa pembuatnya di craft()
    private void addWeapons() {
        ShapedRecipe r = new ShapedRecipe(new NamespacedKey(this, "soul_sword"), weaponItem(WEAPONS.get(0)));
        r.shape("F", "X", "F");
        r.setIngredient('F', Material.PRISMARINE_CRYSTALS);
        r.setIngredient('X', Material.NETHERITE_SWORD);
        Bukkit.addRecipe(r);
    }

    private Weapon weapon(String id) { return WEAPONS.stream().filter(w -> w.id().equals(id)).findFirst().orElseThrow(); }

    // Senjata jiwa hanya bisa dibuat sekali; percobaan kedua meledakkan crafting table
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void craftOnce(org.bukkit.event.inventory.CraftItemEvent e) {
        String id = id(e.getCurrentItem());
        if (id == null || !isWeapon(id) || !(e.getWhoClicked() instanceof Player p) || soul(p) == null) return;
        // hanya klik yang benar-benar menghasilkan item yang dihitung
        boolean valid = e.isShiftClick() ? p.getInventory().firstEmpty() >= 0
                : (e.isLeftClick() || e.isRightClick()) && e.getCursor().getType().isAir();
        if (!valid) { e.setCancelled(true); return; }
        String key = "crafted." + soul(p).name() + (id.equals("undyne_spear") ? "_2" : "");
        if (!data.getBoolean(path(p, key))) {
            set(p, key, true);
            save();
            return;
        }
        e.setCancelled(true);
        Location at = e.getInventory().getLocation();
        later(1, () -> {
            p.closeInventory(); // bahan kembali ke pemain
            if (at == null) return;
            Block table = at.getBlock();
            if (table.getType() != Material.CRAFTING_TABLE) return;
            BlockBreakEvent broken = new BlockBreakEvent(table, p);
            if (!broken.callEvent()) return; // area dilindungi
            table.setType(Material.AIR);
            Location center = table.getLocation().add(0.5, 0.5, 0.5);
            table.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, center, 1);
            table.getWorld().spawnParticle(Particle.LAVA, center, 20, 0.5, 0.3, 0.5, 0);
            table.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 0.8f);
            shatter(center, soul(p) == null ? Soul.DETERMINATION : soul(p), 12);
            p.setVelocity(p.getLocation().getDirection().setY(0).normalize().multiply(-0.8).setY(0.5));
            msg(p, "Jiwamu hanya bisa melahirkan satu senjata!");
        });
    }

    // ---------- soulbound ----------
    private NamespacedKey ownerKey() { return new NamespacedKey(this, "owner"); }

    private ItemStack bind(ItemStack it, UUID owner) {
        ItemMeta m = it.getItemMeta();
        m.getPersistentDataContainer().set(ownerKey(), PersistentDataType.STRING, owner.toString());
        it.setItemMeta(m);
        return it;
    }

    private UUID ownerOf(ItemStack it) {
        if (!isWeapon(id(it))) return null;
        String u = it.getItemMeta().getPersistentDataContainer().get(ownerKey(), PersistentDataType.STRING);
        return u == null ? null : UUID.fromString(u);
    }

    // disimpan dulu di data.yml, jadi aman walau pemilik offline atau inventory penuh
    private void queue(UUID owner, ItemStack it) {
        List<Object> list = new ArrayList<>(data.getList(owner + ".returns", new ArrayList<>()));
        list.add(it.clone());
        data.set(owner + ".returns", list);
        save();
    }

    private void deliver() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            List<?> list = data.getList(path(p, "returns"));
            if (list == null || p.isDead()) continue;
            List<Object> waiting = new ArrayList<>();
            for (Object o : list) {
                if (!(o instanceof ItemStack it)) continue;
                if (p.getInventory().firstEmpty() < 0) { waiting.add(it); continue; }
                p.getInventory().addItem(it);
                p.playSound(p, Sound.ITEM_TRIDENT_RETURN, 1, 1);
                msg(p, "Senjata jiwamu kembali kepadamu.");
            }
            set(p, "returns", waiting.isEmpty() ? null : waiting);
            if (waiting.size() != list.size()) save();
        }
    }

    private void returnItem(Item item) {
        UUID owner = ownerOf(item.getItemStack());
        if (owner == null || !item.isValid()) return;
        ItemStack it = item.getItemStack();
        item.getWorld().spawnParticle(Particle.END_ROD, item.getLocation(), 20, 0.2, 0.3, 0.2, 0.05);
        item.remove();
        queue(owner, it);
    }

    private void watch(Item item, int tick) { // tergeletak 3 detik atau jatuh ke void: pulang
        if (!item.isValid()) return;
        if (tick >= 60 || item.getLocation().getY() < item.getWorld().getMinHeight()) returnItem(item);
        else later(2, () -> watch(item, tick + 2));
    }

    @EventHandler(ignoreCancelled = true)
    public void boundSpawn(ItemSpawnEvent e) {
        if (ownerOf(e.getEntity().getItemStack()) != null) later(1, () -> watch(e.getEntity(), 0));
    }

    @EventHandler(ignoreCancelled = true)
    public void boundBurn(EntityDamageEvent e) { // lava, api, kaktus, ledakan
        if (!(e.getEntity() instanceof Item item) || ownerOf(item.getItemStack()) == null) return;
        e.setCancelled(true);
        returnItem(item);
    }

    @EventHandler(ignoreCancelled = true)
    public void boundDespawn(ItemDespawnEvent e) {
        if (ownerOf(e.getEntity().getItemStack()) != null) returnItem(e.getEntity());
    }

    @EventHandler(ignoreCancelled = true)
    public void boundPickup(EntityPickupItemEvent e) {
        UUID owner = ownerOf(e.getItem().getItemStack());
        if (owner != null && !owner.equals(e.getEntity().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void boundHopper(org.bukkit.event.inventory.InventoryPickupItemEvent e) {
        if (ownerOf(e.getItem().getItemStack()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void boundDeath(PlayerDeathEvent e) { // saat mati, senjata sendiri tidak ikut jatuh
        if (e.getKeepInventory()) return;
        UUID dead = e.getPlayer().getUniqueId();
        for (var drops = e.getDrops().iterator(); drops.hasNext(); ) {
            ItemStack it = drops.next();
            if (!dead.equals(ownerOf(it))) continue;
            queue(dead, it);
            drops.remove();
        }
    }

    // Senjata jiwa tidak bisa dipindah ke penyimpanan apa pun
    private boolean canHold(org.bukkit.event.inventory.InventoryType type) { // inventory sendiri dan alat enchant
        return switch (type) {
            case CRAFTING, CREATIVE, ENCHANTING, ANVIL, GRINDSTONE -> true;
            default -> false;
        };
    }

    private boolean bound(ItemStack it) { return it != null && ownerOf(it) != null; }

    private void deny(Player p) { msg(p, "Senjata jiwa hanya bisa disimpan di inventory-mu."); }

    @EventHandler(ignoreCancelled = true)
    public void storeClick(org.bukkit.event.inventory.InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        ItemStack cursor = e.getCursor(), current = e.getCurrentItem();
        boolean bundle = (bound(cursor) && current != null && current.getType().name().endsWith("BUNDLE"))
                || (bound(current) && cursor.getType().name().endsWith("BUNDLE"));
        boolean blocked = bundle;
        if (!canHold(e.getView().getTopInventory().getType())) {
            boolean top = e.getClickedInventory() == e.getView().getTopInventory();
            int key = e.getHotbarButton();
            if (top && bound(cursor)) blocked = true;
            if (top && key >= 0 && bound(p.getInventory().getItem(key))) blocked = true;
            if (top && e.getClick() == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND
                    && bound(p.getInventory().getItemInOffHand())) blocked = true;
            if (!top && e.isShiftClick() && bound(current)) blocked = true;
        }
        if (blocked) { e.setCancelled(true); deny(p); }
    }

    @EventHandler(ignoreCancelled = true)
    public void storeDrag(org.bukkit.event.inventory.InventoryDragEvent e) {
        if (!bound(e.getOldCursor()) || canHold(e.getView().getTopInventory().getType())) return;
        int size = e.getView().getTopInventory().getSize();
        if (e.getRawSlots().stream().anyMatch(slot -> slot < size)) {
            e.setCancelled(true);
            deny((Player) e.getWhoClicked());
        }
    }

    @EventHandler // item frame, allay, dan sejenisnya
    public void storeEntity(PlayerInteractEntityEvent e) {
        ItemStack held = e.getPlayer().getInventory().getItem(e.getHand());
        if (bound(held) && (e.getRightClicked() instanceof ItemFrame || e.getRightClicked() instanceof Allay)) {
            e.setCancelled(true);
            deny(e.getPlayer());
        }
    }

    @EventHandler
    public void storeStand(PlayerArmorStandManipulateEvent e) {
        if (bound(e.getPlayerItem())) { e.setCancelled(true); deny(e.getPlayer()); }
    }

    @EventHandler(priority = EventPriority.HIGHEST) // pot hias dan rak
    public void storeBlock(PlayerInteractEvent e) {
        if (e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK || !bound(e.getItem())) return;
        Material m = e.getClickedBlock().getType();
        if (m == Material.DECORATED_POT || m.name().endsWith("_SHELF")) {
            e.setCancelled(true);
            deny(e.getPlayer());
        }
    }

    private boolean owns(Player p, String weapon) {
        return active(p) && WEAPONS.stream().anyMatch(w -> w.id().equals(weapon) && w.soul() == soul(p));
    }

    private void weaponHit(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof LivingEntity target)) return;
        if (e.getDamager() instanceof AbstractArrow ar) {
            String tag = ar.getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
            if (tag == null) return;
            if (ar.getShooter() instanceof Player sh && awakened(sh)) e.setDamage(e.getDamage() + 4);
            e.setDamage(e.getDamage() + (tag.equals("charged") ? 12 : tag.equals("light") ? 12 : 6));
            target.addPotionEffect(new PotionEffect(tag.equals("light") ? PotionEffectType.GLOWING : PotionEffectType.SLOWNESS,
                    60, tag.equals("light") ? 0 : 2));
            return;
        }
        if (!(e.getDamager() instanceof Player p) || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        String w = id(p.getInventory().getItemInMainHand());
        if (w == null || !owns(p, w)) return;
        if (target instanceof Player mate && friend(p, mate)) return; // teman: tanpa bonus, api, atau debuff
        double max = p.getAttribute(Attribute.MAX_HEALTH).getValue();
        if (awakened(p)) e.setDamage(e.getDamage() + 2);
        switch (w) {
            case "determination_sword" -> e.setDamage(e.getDamage() + (p.getHealth() <= 6 ? 4 : 2));
            case "bravery_axe" -> { if (p.getHealth() < max / 2) e.setDamage(e.getDamage() * 1.2); }
            case "justice_spear" -> {
                if (target instanceof Player t && num(t, "lv") > 0) e.setDamage(e.getDamage() + 3);
                target.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 60, 0));
            }
            case "perseverance_crossbow" -> target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 1));
            case "empathy_blade" -> {
                if (p.getWorld().getNearbyPlayers(p.getLocation(), 8).stream().anyMatch(o -> o != p && friend(p, o)))
                    e.setDamage(e.getDamage() + 2);
            }
            case "sacrifice_oath" -> { if (p.getHealth() <= 10) e.setDamage(e.getDamage() + 4); }
            case "asgore_trident" -> { e.setDamage(e.getDamage() + 6); target.setFireTicks(80); }
            case "undyne_spear" -> { e.setDamage(e.getDamage() + 5); debuff(target, PotionEffectType.GLOWING, 3, 0); }
            case "integrity_mace" -> { if (p.getFallDistance() > 1.5f) e.setDamage(e.getDamage() + 3); }
            default -> { }
        }
    }

    @EventHandler
    public void useOnEntity(PlayerInteractEntityEvent e) { // klik kanan saat membidik makhluk
        if (e.getHand() != EquipmentSlot.HAND || !(e.getRightClicked() instanceof LivingEntity target)
                || target instanceof AbstractVillager) return;
        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        if (soul(p) == null || p.isSneaking() || !(isSword(held) || held.getType() == Material.MACE) || downed.containsKey(p.getUniqueId())) return; // Shift = ampuni
        String w = id(held);
        if ("justice_hammer".equals(w)) { e.setCancelled(true); hammerSlam(p); return; }
        if (w == null || !isWeapon(w)) return;
        e.setCancelled(true);
        if (!w.equals("kindness_bloom")) slashSkill(p, w);
        else bloom(p, target instanceof Player t ? t : p);
    }

    private void bloom(Player p, Player t) {
        if (!owns(p, "kindness_bloom") || t.isDead() || downed.containsKey(t.getUniqueId()) || downed.containsKey(p.getUniqueId())) return;
        if (left(p, "heal") > 0) { msg(p, "Skill senjata siap dalam " + left(p, "heal") + " detik"); return; }
        double max = t.getAttribute(Attribute.MAX_HEALTH).getValue();
        t.setHealth(Math.min(max, t.getHealth() + (t == p ? 4 : 6) + (awakened(p) ? 4 : 0)));
        cooldown(p, "heal", 15);
        flourish(p, Soul.KINDNESS, "Royal Bloom");
        magicCircle(p.getLocation(), Soul.KINDNESS.color);
        for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), 6)) {
            if (o == p || o == t || !friend(p, o) || o.isDead() || downed.containsKey(o.getUniqueId())) continue;
            o.setHealth(Math.min(o.getAttribute(Attribute.MAX_HEALTH).getValue(), o.getHealth() + 4));
            burst(o, Soul.KINDNESS);
        }
        slash(p, Soul.KINDNESS, 0, 0.6, 0, 6f, 0, 9);
        slashing.add(p.getUniqueId());
        try { // hanya monster dan pemain bukan teman; hewan dan villager aman
            for (LivingEntity le : p.getLocation().getNearbyLivingEntities(7)) {
                if (le == p || le == t || !(le instanceof Monster || le instanceof Player)) continue;
                if (le instanceof Player o && (friend(p, o) || downed.containsKey(o.getUniqueId()))) continue;
                le.damage(10 * power(p), p);
                debuff(le, PotionEffectType.POISON, 5, 1);
                debuff(le, PotionEffectType.SLOWNESS, 4, 1);
            }
        } finally {
            slashing.remove(p.getUniqueId());
        }
        soulSfx(p, Soul.KINDNESS);
        if (t != p) t.playSound(t, Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.6f);
        burst(t, Soul.KINDNESS);
        t.getWorld().spawnParticle(Particle.HEART, t.getLocation().add(0, 2, 0), 5, 0.4, 0.3, 0.4);
        msg(p, t == p ? "Kamu memulihkan diri." : "Kamu memulihkan " + t.getName() + ".");
    }

    private void belowName(Player p) {
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        var obj = board.getObjective("tridente_soul");
        if (obj == null) {
            obj = board.registerNewObjective("tridente_soul", org.bukkit.scoreboard.Criteria.DUMMY, Component.empty());
            obj.setDisplaySlot(org.bukkit.scoreboard.DisplaySlot.BELOW_NAME);
        }
        Soul so = soul(p);
        Component text = so == null || rolling.contains(p.getUniqueId()) ? Component.text("Tanpa jiwa", NamedTextColor.GRAY)
                : Component.text()
                .append(Component.text(String.valueOf(so.glyph), NamedTextColor.WHITE).font(Key.key("tridente", "hud")))
                .append(Component.text(" " + so.title, net.kyori.adventure.text.format.TextColor.color(so.color.asRGB())))
                .build();
        var score = obj.getScore(p.getName());
        score.setScore(0);
        score.numberFormat(io.papermc.paper.scoreboard.numbers.NumberFormat.fixed(text));
    }

    // ---------- skill senjata ----------
    private final Set<UUID> slashing = new HashSet<>();

    private boolean isWeapon(String id) { return WEAPONS.stream().anyMatch(w -> w.id().equals(id)); }
    private boolean matches(Player p, String id) {
        return WEAPONS.stream().anyMatch(w -> w.id().equals(id) && w.soul() == soul(p));
    }

    @EventHandler
    public void crafter(CrafterCraftEvent e) { // blok Crafter tidak punya jiwa
        if (id(e.getResult()) != null) e.setCancelled(true);
    }

    private String skillText(Soul so) {
        return switch (so) {
            case DETERMINATION -> "Klik kanan: Creation Split. Membelah blok dan tanah sejauh 16 blok, menembus armor. Jeda 45 detik.";
            case BRAVERY -> "Klik kanan: Ground Breaker. Loncat lalu hantam tanah, musuh sekitar terpental. Jeda 18 detik.";
            case JUSTICE -> "Klik kanan: Judgment Line. Tebasan jauh, musuh menyala. Jeda 16 detik.";
            case KINDNESS -> "Klik kanan: Royal Bloom. Heal diri atau pemain dibidik, plus teman di sekitar. Musuh dalam 7 blok terluka dan keracunan. Jeda 15 detik.";
            case PATIENCE -> "Tahan tarikan 2,5 detik: Frozen Shot (ledakan es, jeda 10 detik). Klik kiri: Frost Volley, 5 panah (jeda 18 detik). Skill jiwa: tangan kosong + Shift + F.";
            case INTEGRITY -> "Klik kanan: Rune Circle. Tiga denyut rune melukai musuh di sekitar. Jeda 22 detik.";
            case HOPE -> "Klik kiri: Daybreak. Sinar 30 blok menembus tembok tanpa merusaknya, dan memberimu Regen (jeda 18 detik). Klik kanan: tembak panah cahaya.";
            case EMPATHY -> "Klik kanan: Soul Link. Bidik teman: dia pulih 3 hati dan dapat perisai, kamu pulih 1. Bidik musuh: serap darahnya. Jeda 16 detik.";
            case MONSTER -> "Monster Soul tidak punya skill senjata bawaan.";
            case SACRIFICE -> "Klik kanan: Blood Price. Korbankan 2 hati, loncat lalu hantam tanah dengan damage besar. Jeda 20 detik.";
            case PERSEVERANCE -> "Klik kanan: Twin Fang. Menerjang dengan dua gigitan silang yang menarik musuh. Jeda 16 detik.";
        };
    }

    private String skillText(Weapon w) {
        return switch (w.id()) {
            case "asgore_trident" -> "Klik kanan: King's Judgment, musuh 12 blok tunduk 3 detik (jeda 30 detik). Shift+F: Royal Flames, cincin api dan No Mercy (jeda 25 detik). Shift+klik kanan: Blue & Orange, biru harus diam, oranye harus bergerak (jeda 20 detik). F (tanpa Shift): Seven Souls (jeda 90 detik).";
            case "undyne_spear" -> "Klik kanan: Spear Rain, tombak menghujani musuh 20 blok (jeda 14 detik). Shift+F: Green Soul, kunci satu musuh lalu tusuk (jeda 22 detik). Shift+klik kanan: Ground Spears (jeda 16 detik). F (tanpa Shift): The Undying (jeda 90 detik).";
            default -> skillText(w.soul());
        };
    }

    private void explain(Player p, Soul so) {
        msg(p, "== " + so.title + " ==");
        for (String line : about(so).split("\n")) msg(p, line);
        if (so == Soul.MONSTER) msg(p, "Skill kedua: pegang senjata, lalu Shift + F");
        else msg(p, so == Soul.DETERMINATION ? "Skill jiwa: Refuse otomatis, ultimate /soul save" : "Skill jiwa: tangan kosong, lalu Shift + F");
        WEAPONS.stream().filter(w -> w.soul() == so).forEach(w -> {
            msg(p, "Senjata: " + w.name() + (so == Soul.MONSTER ? " (limited, hanya dari admin)" : " (Fragment, Netherite Sword, Fragment, tegak)"));
            msg(p, skillText(w));
        });
    }

    private void slashSkill(Player p, String id) {
        if (!matches(p, id)) { msg(p, "Senjata ini bukan milik jiwamu."); return; }
        if (!owns(p, id)) { msg(p, "Jiwamu retak."); return; }
        if (left(p, "blade") > 0) { msg(p, "Skill senjata siap dalam " + left(p, "blade") + " detik"); return; }
        Soul so = soul(p);
        if (so == Soul.MONSTER) { monsterCast(p, id, 1); return; }
        int cd = switch (so) {
            case EMPATHY -> 16;
            case HOPE -> 18;
            case SACRIFICE -> 20;
            case DETERMINATION -> 45;
            case BRAVERY, PATIENCE -> 18;
            case INTEGRITY -> 22;
            default -> 16;
        };
        cooldown(p, "blade", reduced(p, cd));
        flourish(p, so, skillName(so));
        if (awakened(p)) later(36, () -> awakenBurst(p, so));
        vfx(p, so);
        pose(p, so);
        switch (so) {
            case DETERMINATION -> {
                strike(p, so, 18, 12, 0.75);
                if (getConfig().getBoolean("hancurkan-blok")) split(p);
            }
            case BRAVERY -> later(15, () -> { // hantaman setelah loncat
                strike(p, so, 8, 14, -1);
                if (p.isOnline()) shatter(p.getLocation(), so, 14);
            });
            case JUSTICE -> strike(p, so, 16, 12, 0.8);
            case PATIENCE -> later(20, () -> strike(p, so, 10, 14, 0)); // tahan dulu, baru menebas
            case INTEGRITY -> {
                for (int i = 0; i < 3; i++) later(i * 12L, () -> {
                    if (!p.isOnline()) return;
                    magicCircle(p.getLocation(), so.color);
                    strike(p, so, 8, 6, -1);
                });
            }
            case HOPE -> {
                daybreak(p);
                effect(p, PotionEffectType.REGENERATION, 5, 1);
            }
            case EMPATHY -> {
                if (p.getTargetEntity(12) instanceof Player mate && friend(p, mate) && !mate.isDead()
                        && !downed.containsKey(mate.getUniqueId())) {
                    mend(mate, 6); // teman pulih 3 hati, pemakai 1 hati
                    mend(p, 2);
                    burst(mate, so);
                    effect(mate, PotionEffectType.ABSORPTION, 10, 1); // perisai 4 hati tambahan
                    effect(mate, PotionEffectType.RESISTANCE, 6, 0);
                    mate.playSound(mate, Sound.ITEM_SHIELD_BLOCK, 1, 1.4f);
                    msg(mate, p.getName() + " melindungimu dengan perisai.");
                    shield(mate, so.color, 0);
                } else if (strike(p, so, 16, 12, 0.8) > 0 && !p.isDead()) {
                    mend(p, 6);
                }
            }
            case SACRIFICE -> {
                p.setHealth(Math.max(2, p.getHealth() - 4)); // harga hantaman: 2 hati
                later(15, () -> {
                    strike(p, so, 8, 18, -1);
                    if (p.isOnline()) shatter(p.getLocation(), so, 14);
                });
            }
            case PERSEVERANCE -> {
                strike(p, so, 9, 8, 0.2);
                later(12, () -> strike(p, so, 9, 8, 0.2));
            }
            default -> { }
        }
    }

    // kubah perisai yang berputar mengikuti teman selama 6 detik
    private void shield(Player t, Color c, int tick) {
        if (!t.isOnline() || t.isDead() || tick > 120) return;
        for (int i = 0; i < 24; i++) {
            double y = 1 - 2.0 * (i + 0.5) / 24, r = Math.sqrt(1 - y * y), a = i * 2.39996 + tick * 0.12;
            dot(t.getLocation().add(Math.cos(a) * r * 1.3, 1 + y * 1.3, Math.sin(a) * r * 1.3), c, 0.9f);
        }
        later(4, () -> shield(t, c, tick + 4));
    }

    // Tembakan cahaya yang menembus tembok, tanpa merusak blok
    private void daybreak(Player p) {
        Location start = p.getEyeLocation();
        Vector dir = start.getDirection().normalize();
        Set<UUID> hit = new HashSet<>();
        for (int i = 1; i <= 30; i++) {
            final int step = i;
            later(i / 3, () -> { // 3 blok per tick
                if (!p.isOnline() || p.isDead() || downed.containsKey(p.getUniqueId())) return;
                Location at = start.clone().add(dir.clone().multiply(step));
                World w = at.getWorld();
                dot(at, Color.WHITE, 3f);
                w.spawnParticle(Particle.END_ROD, at, 4, 0.25, 0.25, 0.25, 0.02);
                if (step % 3 == 0) {
                    w.spawnParticle(Particle.DUST, at, 20, 0.6, 0.6, 0.6, 0, new Particle.DustOptions(Soul.HOPE.color, 1.8f));
                    w.playSound(at, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.8f, 0.8f + step * 0.03f);
                }
                slashing.add(p.getUniqueId());
                try {
                    for (LivingEntity le : at.getNearbyLivingEntities(3)) {
                        if (le == p || le instanceof ArmorStand || !hit.add(le.getUniqueId())) continue;
                        if (le instanceof Player o && (friend(p, o) || downed.containsKey(o.getUniqueId()))) continue;
                        le.damage(16 * power(p), p);
                        debuff(le, PotionEffectType.GLOWING, 6, 0);
                        debuff(le, PotionEffectType.BLINDNESS, 3, 0);
                        shatter(le.getLocation(), Soul.HOPE, 6);
                    }
                } finally {
                    slashing.remove(p.getUniqueId());
                }
            });
        }
        sfx(p, 0, Sound.ENTITY_WARDEN_SONIC_BOOM, 0.8f, 1.6f);
        sfx(p, 1, Sound.ENTITY_LIGHTNING_BOLT_IMPACT, 1f, 1.4f);
    }

    private void mend(Player t, double amount) {
        t.setHealth(Math.min(t.getAttribute(Attribute.MAX_HEALTH).getValue(), t.getHealth() + amount));
        t.getWorld().spawnParticle(Particle.HEART, t.getLocation().add(0, 2, 0), 5, 0.4, 0.3, 0.4);
    }

    // ---------- awakening ----------
    private final Map<UUID, Integer> awakeStep = new HashMap<>();

    private void crown(ItemStack it, Weapon w) { // nama dan keterangan versi awakening
        dress(it, w);
        ItemMeta m = it.getItemMeta();
        m.displayName(gradient("✦✦ Awakened " + w.name() + " ✦✦", w.soul().color));
        List<Component> lore = new ArrayList<>(m.lore());
        lore.add(gradient("AWAKENED: combo 6 gerakan, skill lebih dahsyat, menghancurkan blok.", w.soul().color));
        m.lore(lore);
        it.setItemMeta(m);
    }

    private ItemStack pureSoul(Soul so) {
        ItemStack it = item("pure_soul_" + so.name().toLowerCase(Locale.ROOT), Material.NETHER_STAR, "Pure Soul " + so.title);
        ItemMeta m = it.getItemMeta();
        m.displayName(gradient("✦ Pure Soul of " + so.title + " ✦", so.color));
        m.lore(List.of(line("Item event. Bisa dipakai semua pemain.", NamedTextColor.GRAY),
                line("Klik kanan untuk membangkitkan senjatamu.", NamedTextColor.WHITE)));
        m.setEnchantmentGlintOverride(true);
        it.setItemMeta(m);
        return it;
    }

    private void refreshWeapons(Player p) {
        for (ItemStack it : p.getInventory().getContents()) {
            String id = id(it);
            WEAPONS.stream().filter(w -> w.id().equals(id) && w.soul() == soul(p)).findFirst().ifPresent(w -> crown(it, w));
        }
    }

    private void breakBlock(Player p, Block b) {
        if (b.getType().isAir() || b.isLiquid() || b.getType().getHardness() < 0 || b.getType().getHardness() > 20) return;
        if (b.getState() instanceof org.bukkit.block.TileState) return; // peti dan sejenisnya aman
        if (b.getType() == Material.MUSHROOM_STEM && ores(b.getChunk()).contains(spot(b))) return;
        BlockBreakEvent ev = new BlockBreakEvent(b, p);
        if (ev.callEvent()) b.setType(Material.AIR);
    }

    private void crater(Player p, Location center, int radius) {
        if (!getConfig().getBoolean("hancurkan-blok")) return;
        int floor = p.getLocation().getBlockY() - 1; // hanya satu lapis ke dalam tanah
        for (int x = -radius; x <= radius; x++)
            for (int y = -radius; y <= radius; y++)
                for (int z = -radius; z <= radius; z++) {
                    if (x * x + y * y + z * z > radius * radius) continue;
                    Block b = center.getBlock().getRelative(x, y, z);
                    if (b.getY() >= floor) breakBlock(p, b);
                }
    }

    // kawah kecil untuk senjata Monster
    private void monsterBreak(Player p, Location at, int radius) {
        if (getConfig().getBoolean("monster-hancurkan-blok")) crater(p, at, radius);
    }

    private Location inFront(Player p, double distance) {
        return p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(distance));
    }

    private void awakenSwing(Player p, Soul so, long now) { // combo 6 gerakan
        int step = (awakeStep.getOrDefault(p.getUniqueId(), -1) + 1) % 6;
        awakeStep.put(p.getUniqueId(), step);
        switch (step) {
            case 0 -> slash(p, so, 0.5, 1.2, 35, 3f, 0, 6); // diagonal
            case 1 -> slash(p, so, 0.5, 1.2, -215, 3f, 0, 6); // diagonal balik
            case 2 -> { // tusukan: tebasan melesat ke depan
                slash(p, so, 0.8, 1.2, 0, 2.5f, 0.9, 9);
                strike(p, so, 7, 3, 0.85);
                sfx(p, 0, Sound.ITEM_TRIDENT_RIPTIDE_1, 0.6f, 1.6f);
            }
            case 3 -> { // silang
                slash(p, so, 0.6, 1.2, 45, 3.5f, 0, 7);
                slash(p, so, 0.6, 1.2, 135, 3.5f, 0, 7);
                sfx(p, 0, Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.8f, 0.9f);
            }
            case 4 -> { // tebasan atas ke bawah, dua kali
                slash(p, so, 0.5, 1.4, -90, 3.5f, 0, 6);
                later(4, () -> { if (p.isOnline()) slash(p, so, 0.9, 1.2, 90, 3.8f, 0.4, 7); });
            }
            default -> awakenFinisher(p, so);
        }
        sfx(p, 0, Sound.ENTITY_BREEZE_SHOOT, 0.6f, 0.8f + step * 0.15f);
        Vector dir = p.getLocation().getDirection().setY(0).normalize();
        if (step == 5) crater(p, p.getLocation().add(0, 1, 0).add(dir.multiply(2.5)), 1); // hanya penutup combo
    }

    private void awakenFinisher(Player p, Soul so) { // penutup, beda tiap jiwa
        slash(p, so, 0.5, 1.2, 0, 4.5f, 0, 8);
        slash(p, so, 0.5, 1.2, 180, 4.5f, 0, 8);
        strike(p, so, 6, 7, -1);
        shatter(p.getLocation(), so, 10);
        magicCircle(p.getLocation(), so.color);
        switch (so) {
            case BRAVERY, SACRIFICE -> { // hantaman tanah
                ring(p.getLocation(), so.color, 5);
                sfx(p, 0, Sound.ITEM_MACE_SMASH_GROUND_HEAVY, 1f, 0.8f);
            }
            case JUSTICE, HOPE -> { // tiga tebasan terbang
                for (float roll : new float[]{90, 30, -30}) slash(p, so, 1, 1.2, roll, 2.5f, 1.1, 10);
                sfx(p, 0, Sound.ENTITY_LIGHTNING_BOLT_IMPACT, 0.6f, 1.5f);
            }
            case KINDNESS, EMPATHY -> { // pemulihan kecil
                mend(p, 2);
                sfx(p, 0, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.2f);
            }
            case PERSEVERANCE, INTEGRITY -> { // pusaran dua lapis
                later(5, () -> { if (p.isOnline()) slash(p, so, 0, 1.8, 20, 5f, 0, 8); });
                helix(p, so.color);
                sfx(p, 0, Sound.ITEM_TRIDENT_RIPTIDE_3, 0.8f, 1.2f);
            }
            default -> sfx(p, 0, Sound.ENTITY_GENERIC_EXPLODE, 0.7f, 1.2f);
        }
    }

    private void awakenBurst(Player p, Soul so) { // gelombang kedua skill
        if (!p.isOnline() || p.isDead() || downed.containsKey(p.getUniqueId())) return;
        boolean ranged = so == Soul.HOPE || so == Soul.PATIENCE;
        magicCircle(p.getLocation(), so.color);
        for (int i = 0; i < 4; i++) slash(p, so, 1.5, 1.2, i * 45f, 6f, 0.25, 10);
        strike(p, so, ranged ? 16 : 11, ranged ? 14 : 10, -1);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4;
            Location at = p.getLocation().add(Math.cos(a) * (ranged ? 7 : 4), 0, Math.sin(a) * (ranged ? 7 : 4));
            for (double y = 0; y < 6; y += 0.4) dot(at.clone().add(0, y, 0), so.color, 2.2f);
            shatter(at, so, 4);
        }
        Vector dir = p.getLocation().getDirection().setY(0).normalize();
        crater(p, p.getLocation().add(0, 1, 0).add(dir.multiply(4)), 2);
        sfx(p, 0, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 1f, 0.8f);
        sfx(p, 0, Sound.ENTITY_GENERIC_EXPLODE, 1f, 0.6f);
        sfx(p, 4, Sound.ENTITY_WARDEN_SONIC_BOOM, 0.8f, 1f);
    }

    @EventHandler
    public void awakenArrow(ProjectileHitEvent e) { // hantaman panah awakening
        if (!(e.getEntity() instanceof AbstractArrow ar) || !(ar.getShooter() instanceof Player p)
                || !ar.getPersistentDataContainer().has(itemKey, PersistentDataType.STRING) || !awakened(p) || soul(p) == null) return;
        Location at = ar.getLocation();
        shatter(at, soul(p), 8);
        at.getWorld().spawnParticle(Particle.EXPLOSION, at, 2);
        at.getWorld().playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 0.7f, 1.3f);
        crater(p, at, 0); // satu blok saja
    }

    // width: -1 = sekeliling, mendekati 1 = lurus ke depan
    private int strike(Player p, Soul so, double range, double damage, double width) {
        if (!p.isOnline() || p.isDead() || downed.containsKey(p.getUniqueId())) return 0;
        int hits = 0;
        Vector look = p.getEyeLocation().getDirection();
        slashing.add(p.getUniqueId());
        try {
            for (Entity en : p.getNearbyEntities(range, range, range)) {
                if (!(en instanceof LivingEntity le) || !p.hasLineOfSight(le)) continue;
                if (en instanceof ArmorStand || (en instanceof Tameable pet && p.getUniqueId().equals(pet.getOwnerUniqueId()))) continue;
                if (en instanceof Player o && (friend(p, o) || downed.containsKey(o.getUniqueId()))) continue;
                Vector to = le.getLocation().add(0, 1, 0).toVector().subtract(p.getEyeLocation().toVector());
                if (to.length() > range || to.lengthSquared() == 0) continue;
                double facing = to.clone().normalize().dot(look);
                if (facing < width && !(to.length() <= 4.5 && facing > -0.2)) continue;
                if (so == Soul.DETERMINATION)
                    le.damage(damage * power(p), org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.MAGIC)
                            .withCausingEntity(p).withDirectEntity(p).build());
                else le.damage(damage * power(p), p);
                hits++;
                le.getWorld().playSound(le.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.8f, 0.8f);
                shatter(le.getLocation(), so, 4);
                afflict(le, so, to);
            }
        } finally {
            slashing.remove(p.getUniqueId());
        }
        return hits;
    }

    // efek tambahan tiap jiwa saat skill senjata kena
    private void afflict(LivingEntity le, Soul so, Vector to) {
        Vector away = to.clone().setY(0);
        if (away.lengthSquared() > 0) away.normalize();
        switch (so) {
            case DETERMINATION -> { debuff(le, PotionEffectType.WITHER, 4, 1); le.setVelocity(away.multiply(0.8).setY(0.4)); }
            case BRAVERY -> { debuff(le, PotionEffectType.SLOWNESS, 4, 1); le.setFireTicks(80); le.setVelocity(new Vector(0, 0.9, 0)); }
            case JUSTICE -> { debuff(le, PotionEffectType.GLOWING, 8, 0); debuff(le, PotionEffectType.WEAKNESS, 5, 0); }
            case PATIENCE -> { debuff(le, PotionEffectType.SLOWNESS, 5, 3); le.setFreezeTicks(200); }
            case INTEGRITY -> { debuff(le, PotionEffectType.WEAKNESS, 4, 0); le.setVelocity(away.multiply(0.6).setY(0.35)); }
            case PERSEVERANCE -> {
                debuff(le, PotionEffectType.SLOWNESS, 4, 2);
                debuff(le, PotionEffectType.POISON, 5, 1);
                le.setVelocity(away.multiply(-0.9).setY(0.3));
            }
            case EMPATHY -> { debuff(le, PotionEffectType.WEAKNESS, 5, 1); debuff(le, PotionEffectType.SLOWNESS, 4, 1); }
            case SACRIFICE -> { debuff(le, PotionEffectType.WITHER, 5, 1); le.setVelocity(away.multiply(1.1).setY(0.6)); }
            default -> { }
        }
    }

    private void debuff(LivingEntity le, PotionEffectType type, int seconds, int amp) {
        le.addPotionEffect(new PotionEffect(type, seconds * 20, amp));
    }

    private void split(Player p) { // parit selebar 5: 3 blok masuk tanah, 4 blok ke atas, sejauh 16 blok
        Location start = p.getLocation().getBlock().getLocation().add(0.5, 0, 0.5);
        Vector dir = p.getLocation().getDirection().setY(0).normalize();
        Vector right = dir.clone().crossProduct(new Vector(0, 1, 0));
        int wide = 2, reach = 16; // awakening tidak lagi memperbesar parit
        for (int i = 2; i <= reach; i++) {
            final int step = i;
            later(step, () -> {
                if (!p.isOnline()) return;
                Location center = start.clone().add(dir.clone().multiply(step));
                for (int side = -wide; side <= wide; side++) {
                    int depth = Math.abs(side) == wide ? 1 : 3; // tepi dangkal supaya bentuknya seperti belahan
                    for (int up = -depth; up <= 3; up++) {
                        Block b = center.clone().add(right.clone().multiply(side)).add(0, up, 0).getBlock();
                        if (b.getType().isAir() || b.getType().getHardness() < 0) continue; // bedrock aman
                        if (b.getType() == Material.MUSHROOM_STEM && ores(b.getChunk()).contains(spot(b))) continue;
                        BlockBreakEvent ev = new BlockBreakEvent(b, p);
                        if (!ev.callEvent()) continue;
                        if (b.getState() instanceof org.bukkit.block.TileState) b.breakNaturally(); // isi peti tidak hilang
                        else b.setType(Material.AIR); // tanpa drop supaya tidak lag
                    }
                }
                World w = center.getWorld();
                if (step % 3 == 0) shatter(center.clone().add(0, -2, 0), Soul.DETERMINATION, 6);
                if (step % 2 == 0) {
                    w.spawnParticle(Particle.EXPLOSION, center, 3, 1.2, 0.5, 1.2);
                    w.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 0.6f + step * 0.02f);
                }
                if (step % 5 == 0) w.playSound(center, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.7f, 1.2f);
            });
        }
    }

    // ---------- VFX ----------
    private final Map<UUID, Long> lastSwing = new HashMap<>();

    private float turn;

    // Sabit datar beranimasi (4 frame) yang mengelilingi pemain
    private void slash(Player p, Soul so, double ahead, double height, float roll, float radius, double speed, int life) {
        slash(p, so.name().toLowerCase(Locale.ROOT), so, ahead, height, roll, radius, speed, life);
    }

    private void slash(Player p, String art, Soul so, double ahead, double height, float roll, float radius, double speed, int life) {
        Location at = p.getLocation().add(0, height, 0);
        at.setPitch(0);
        at.setYaw(at.getYaw() + turn);
        Vector dir = at.getDirection();
        at.add(dir.clone().multiply(ahead));
        ItemStack[] frames = new ItemStack[7];
        for (int i = 0; i < 7; i++) {
            frames[i] = new ItemStack(Material.PAPER);
            ItemMeta m = frames[i].getItemMeta();
            m.setItemModel(new NamespacedKey("tridente", "slash_" + art + "_" + i));
            legacy(m, "slash_" + art + "_" + i);
            frames[i].setItemMeta(m);
        }
        float size = radius * 2.05f;
        sparks(at, dir, art.equals("asgore") ? Color.RED : art.equals("undyne") ? Color.fromRGB(0, 200, 255) : so.color, roll, radius);
        at.getWorld().playSound(at, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.6f, 0.8f + ThreadLocalRandom.current().nextFloat() * 0.5f);
        at.getWorld().playSound(at, Sound.ENTITY_BREEZE_SHOOT, 0.35f, 1.5f);
        at.getWorld().playSound(at, Sound.BLOCK_AMETHYST_BLOCK_HIT, 0.6f, 1.6f);
        ItemDisplay d = at.getWorld().spawn(at, ItemDisplay.class, x -> {
            x.setItemStack(frames[0]);
            x.setPersistent(false);
            x.setBrightness(new Display.Brightness(15, 15));
            x.setTeleportDuration(1);
            x.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(),
                    new org.joml.Quaternionf().rotateZ((float) Math.toRadians(roll)),
                    new org.joml.Vector3f(size, size, size), new org.joml.Quaternionf()));
        });
        Vector move = dir.clone().multiply(speed);
        int total = life * 2 + 14; // lama tebasan terlihat
        for (int i = 1; i < total; i++) {
            int tick = i;
            later(i, () -> {
                if (!d.isValid()) return;
                int hold = total / 2;
                int frame = tick < 2 ? 0 : tick < 4 ? 1 : tick < hold ? 2 : 3 + (tick - hold) * 4 / (total - hold);
                d.setItemStack(frames[Math.min(6, frame)]);
                if (speed != 0 && tick < life) d.teleport(d.getLocation().add(move));
            });
        }
        later(total, d::remove);
    }

    private void later(long ticks, Runnable r) { Bukkit.getScheduler().runTaskLater(this, r, ticks); }

    private void dot(Location at, Color c, float size) {
        at.getWorld().spawnParticle(Particle.DUST, at, 1, 0, 0, 0, 0, new Particle.DustOptions(c, size));
    }

    private void ring(Location center, Color c, double radius) {
        for (int i = 0; i < 40; i++) {
            double a = i * Math.PI / 20;
            dot(center.clone().add(Math.cos(a) * radius, 0.15, Math.sin(a) * radius), c, 1.2f);
        }
    }

    private void magicCircle(Location center, Color c) { // dua cincin dan bintang
        ring(center, c, 2.2);
        ring(center, Color.WHITE, 1.5);
        for (int k = 0; k < 5; k++) {
            double a = k * Math.PI * 2 / 5, b = (k + 2) * Math.PI * 2 / 5;
            for (double t = 0; t < 1; t += 0.1)
                dot(center.clone().add(2.2 * (Math.cos(a) * (1 - t) + Math.cos(b) * t), 0.15,
                        2.2 * (Math.sin(a) * (1 - t) + Math.sin(b) * t)), c, 0.9f);
        }
    }

    private void helix(Player p, Color c) {
        for (int i = 0; i < 16; i++) {
            final int n = i;
            later(i / 2, () -> {
                for (int k = 0; k < 2; k++) {
                    double a = n * 0.55 + k * Math.PI;
                    dot(p.getLocation().add(Math.cos(a), n * 0.15, Math.sin(a)), c, 1.3f);
                }
            });
        }
    }

    private void sfx(Player p, long delay, Sound sound, float volume, float pitch) {
        later(delay, () -> { if (p.isOnline()) p.getWorld().playSound(p.getLocation(), sound, volume, pitch); });
    }

    // Efek hantaman: pecahan blok terpental (hiasan saja, dunia tidak berubah)
    private void shatter(Location at, Soul so, int pieces) {
        Material m = switch (so) {
            case DETERMINATION, BRAVERY -> Material.MAGMA_BLOCK;
            case JUSTICE -> Material.GOLD_BLOCK;
            case KINDNESS -> Material.MOSS_BLOCK;
            case PATIENCE -> Material.PACKED_ICE;
            case INTEGRITY -> Material.BLUE_ICE;
            case HOPE -> Material.QUARTZ_BLOCK;
            case EMPATHY -> Material.PINK_CONCRETE;
            case MONSTER -> Material.QUARTZ_BLOCK;
            case SACRIFICE -> Material.BROWN_TERRACOTTA;
            case PERSEVERANCE -> Material.AMETHYST_BLOCK;
        };
        World w = at.getWorld();
        w.spawnParticle(Particle.BLOCK, at.clone().add(0, 0.3, 0), 25, 0.7, 0.3, 0.7, m.createBlockData());
        if (so == Soul.DETERMINATION || so == Soul.BRAVERY)
            w.spawnParticle(Particle.LAVA, at, 6, 0.6, 0.2, 0.6, 0);
        for (int i = 0; i < pieces; i++) {
            var r = ThreadLocalRandom.current();
            float size = (float) r.nextDouble(0.2, 0.5);
            BlockDisplay d = w.spawn(at.clone(), BlockDisplay.class, x -> {
                x.setBlock(m.createBlockData());
                x.setPersistent(false);
                x.setTeleportDuration(1);
                x.setBrightness(new Display.Brightness(15, 15));
                x.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(-size / 2, 0, -size / 2),
                        new org.joml.Quaternionf().rotateXYZ(r.nextFloat() * 3, r.nextFloat() * 3, 0),
                        new org.joml.Vector3f(size, size, size), new org.joml.Quaternionf()));
            });
            Vector v = new Vector(r.nextDouble(-0.25, 0.25), r.nextDouble(0.3, 0.6), r.nextDouble(-0.25, 0.25));
            for (int t = 1; t <= 14; t++) {
                double fall = v.getY() - 0.07 * t;
                later(t, () -> { if (d.isValid()) d.teleport(d.getLocation().add(v.getX(), fall, v.getZ())); });
            }
            later(15, d::remove);
        }
    }

    private void sparks(Location center, Vector dir, Color color, float roll, float radius) {
        Vector right = dir.clone().crossProduct(new Vector(0, 1, 0)).normalize();
        double t = Math.toRadians(roll);
        Vector side = right.multiply(Math.cos(t)).add(new Vector(0, Math.sin(t), 0));
        World w = center.getWorld();
        for (int deg = -100; deg <= 100; deg += 12) {
            double a = Math.toRadians(deg);
            Location at = center.clone().add(dir.clone().multiply(Math.cos(a)).add(side.clone().multiply(Math.sin(a))).multiply(radius));
            w.spawnParticle(Particle.DUST, at, 2, 0.15, 0.15, 0.15, 0, new Particle.DustOptions(color, 1.1f));
            if (deg % 24 == 0) w.spawnParticle(Particle.CRIT, at, 2, 0.1, 0.1, 0.1, 0.2);
            if (deg % 48 == 0) w.spawnParticle(Particle.END_ROD, at, 1, 0, 0, 0, 0.05);
        }
    }

    // Gerakan khas saat skill pedang (tidak semua jiwa)
    private final Map<UUID, Long> softFall = new HashMap<>();

    private void pose(Player p, Soul so) {
        Vector flat = p.getLocation().getDirection().setY(0).normalize();
        switch (so) {
            case BRAVERY, SACRIFICE -> { // loncat lalu menghantam
                hop(p, new Vector(0, 0.85, 0));
                later(10, () -> {
                    if (p.isOnline() && !p.isDead()) p.setVelocity(flat.clone().multiply(0.6).setY(-1.1));
                });
            }
            case PERSEVERANCE -> hop(p, flat.clone().multiply(1.1).setY(0.25));
            case DETERMINATION -> hop(p, new Vector(0, 0.45, 0));
            case JUSTICE -> hop(p, flat.clone().multiply(-0.8).setY(0.35)); // mundur sambil menembak tebasan
            case PATIENCE -> { // kuda-kuda jongkok
                p.setPose(Pose.SNEAKING, true);
                later(20, () -> { if (!downed.containsKey(p.getUniqueId())) p.setPose(Pose.STANDING, false); });
            }
            default -> { }
        }
    }

    private void hop(Player p, Vector v) {
        softFall.put(p.getUniqueId(), System.currentTimeMillis() + 4000);
        p.setVelocity(v);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.LOW)
    public void noFall(EntityDamageEvent e) {
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL
                && softFall.getOrDefault(e.getEntity().getUniqueId(), 0L) > System.currentTimeMillis()) e.setCancelled(true);
    }

    // Melayang selama gacha
    private final Set<UUID> flightGiven = new HashSet<>();

    private void lift(Player p) {
        if (!p.getAllowFlight()) { p.setAllowFlight(true); flightGiven.add(p.getUniqueId()); }
        p.getAttribute(Attribute.GRAVITY).setBaseValue(0);
        hover(p, p.getLocation().getY() + 6, 0);
    }

    private void hover(Player p, double targetY, int tick) {
        if (!p.isOnline() || !rolling.contains(p.getUniqueId()) || tick > 400) return;
        double diff = targetY - p.getLocation().getY();
        p.setVelocity(new Vector(0, diff > 0.1 ? 0.12 : Math.sin(tick / 6.0) * 0.02, 0));
        Soul so = soul(p);
        for (int k = 0; k < 3; k++) {
            double a = tick * 0.25 + k * Math.PI * 2 / 3;
            dot(p.getLocation().add(Math.cos(a) * 1.2, 0.2 + (tick % 30) / 15.0, Math.sin(a) * 1.2),
                    ROLLABLE[(tick / 6 + k) % ROLLABLE.length].color, 1.3f);
        }
        if (so != null && tick % 6 == 0)
            p.getWorld().spawnParticle(Particle.END_ROD, p.getLocation(), 4, 0.6, 0.1, 0.6, 0.03);
        later(2, () -> hover(p, targetY, tick + 2));
    }

    private void land(Player p) {
        p.getAttribute(Attribute.GRAVITY).setBaseValue(0.08);
        if (flightGiven.remove(p.getUniqueId())) { p.setFlying(false); p.setAllowFlight(false); }
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 200, 0, false, false, false));
    }

    @EventHandler public void landOnQuit(PlayerQuitEvent e) { // jangan sampai tetap melayang
        if (rolling.contains(e.getPlayer().getUniqueId()) || flightGiven.contains(e.getPlayer().getUniqueId())) land(e.getPlayer());
    }

    // Kamera berputar selama roll, makin lama makin cepat
    private void spin(Player p, float yaw, int tick) {
        if (!p.isOnline() || !rolling.contains(p.getUniqueId()) || tick > 500) return;
        float next = yaw + (float) Math.min(12, 1.5 + tick / 15.0);
        try { p.setRotation(next, 5); }
        catch (UnsupportedOperationException ex) { return; }
        later(1, () -> spin(p, next, tick + 1));
    }

    private void skyBurst(Player p, Soul so) { // ledakan di puncak, lalu turun perlahan
        World w = p.getWorld();
        Location c = p.getLocation().add(0, 1, 0);
        w.spawnParticle(Particle.EXPLOSION_EMITTER, c, 2);
        w.spawnParticle(Particle.FIREWORK, c, 250, 0.3, 0.3, 0.3, 0.6);
        for (int ray = 0; ray < 24; ray++) { // semburan cahaya ke segala arah
            double a = ray * Math.PI / 12, up = (ray % 3 - 1) * 0.5;
            Vector v = new Vector(Math.cos(a), up, Math.sin(a)).normalize();
            for (double d = 1; d <= 7; d += 0.5) {
                double dist = d;
                later((long) d, () -> dot(c.clone().add(v.clone().multiply(dist)), so.color, 2.2f));
            }
        }
        shatter(c, so, 30);
        w.playSound(c, Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 0.6f);
        w.playSound(c, Sound.ENTITY_FIREWORK_ROCKET_LARGE_BLAST, 1.5f, 0.8f);
        w.playSound(c, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.8f, 1.3f);

        // tetap melayang sebentar, baru turun
        softFall.put(p.getUniqueId(), System.currentTimeMillis() + 15000);
        if (!p.getAllowFlight()) { p.setAllowFlight(true); flightGiven.add(p.getUniqueId()); }
        p.getAttribute(Attribute.GRAVITY).setBaseValue(0);
        p.setVelocity(new Vector(0, 0, 0));
        later(30, () -> { if (p.isOnline()) land(p); });
    }

    // Aura di badan pemegang Soul Sword
    private int auraTick;

    private final Map<UUID, List<ItemDisplay>> orbit = new HashMap<>();

    private void clearOrbit(UUID u) {
        List<ItemDisplay> old = orbit.remove(u);
        if (old != null) old.forEach(ItemDisplay::remove);
    }

    // aura besar khusus senjata monster
    private void monsterAura(Player p, String w) {
        double t = auraTick * 0.25;
        Location base = p.getLocation();
        if (w.equals("asgore_trident")) {
            for (int k = 0; k < 2; k++) { // pilar api berpilin
                double a = t * 2 + k * Math.PI, y = (auraTick % 12) * 0.2;
                p.getWorld().spawnParticle(Particle.FLAME, base.clone().add(Math.cos(a), y, Math.sin(a)), 2, 0.05, 0.05, 0.05, 0.005);
            }
            for (int i = 0; i < 9; i++) { // mahkota api
                double a = i * Math.PI * 2 / 9 + t * 0.3;
                dot(base.clone().add(Math.cos(a) * 0.45, 2.3 + (i % 3 == 0 ? 0.25 : 0), Math.sin(a) * 0.45), Color.fromRGB(255, 190, 30), 0.7f);
            }
            if (auraTick % 8 == 0) ring(base, Color.fromRGB(230, 20, 20), 1.8);
        } else {
            List<ItemDisplay> list = orbit.get(p.getUniqueId());
            if (list == null || list.stream().anyMatch(d -> !d.isValid() || d.getWorld() != p.getWorld())) {
                clearOrbit(p.getUniqueId());
                list = new ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    ItemDisplay d = spear(base.clone().add(0, 1.4, 0), new Vector(0, 1, 0));
                    d.setTeleportDuration(3);
                    var tr = d.getTransformation();
                    tr.getScale().set(0.45f);
                    d.setTransformation(tr);
                    list.add(d);
                }
                orbit.put(p.getUniqueId(), list);
            }
            for (int i = 0; i < list.size(); i++) { // tiga tombak kecil mengorbit
                double a = t + i * Math.PI * 2 / 3;
                Location at = base.clone().add(Math.cos(a) * 1.4, 1.3 + Math.sin(t * 2 + i) * 0.2, Math.sin(a) * 1.4);
                at.setDirection(new Vector(0, 0, 1));
                list.get(i).teleport(at);
                dot(at, Color.fromRGB(40, 230, 255), 0.9f);
            }
            p.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, base.clone().add(0, 0.2, 0), 4, 0.5, 0.1, 0.5, 0.02);
        }
    }

    private void aura() {
        auraTick++;
        Set<UUID> orbiting = new HashSet<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            String w = id(p.getInventory().getItemInMainHand());
            if (w == null || !isWeapon(w) || !owns(p, w) || downed.containsKey(p.getUniqueId())
                    || p.getGameMode() == GameMode.SPECTATOR) continue;
            Soul so = soul(p);
            if (auraTick % 5 == 0) { if (so == Soul.MONSTER) monsterHold(p, w); else holdBuff(p, so); }
            if (p.isInvisible()) continue; // jangan membocorkan posisi
            if (w.equals("asgore_trident") || w.equals("undyne_spear")) {
                monsterAura(p, w);
                if (w.equals("undyne_spear")) orbiting.add(p.getUniqueId());
            }
            Color c = tint(w, so);
            for (int k = 0; k < 3; k++) { // tiga pusaran naik
                double a = auraTick * 0.5 + k * Math.PI * 2 / 3;
                dot(p.getLocation().add(Math.cos(a) * 0.8, 0.1 + ((auraTick + k * 5) % 15) * 0.15, Math.sin(a) * 0.8), c, 1.1f);
            }
            if (auraTick % 3 == 0) {
                p.getWorld().spawnParticle(Particle.DUST, p.getLocation().add(0, 1, 0), 5, 0.4, 0.7, 0.4, 0,
                        new Particle.DustOptions(c, 0.8f));
                p.getWorld().spawnParticle(w.equals("asgore_trident") ? Particle.FLAME : w.equals("undyne_spear") ? Particle.ELECTRIC_SPARK : auraAccent(so), p.getLocation().add(0, 1, 0), 2, 0.4, 0.6, 0.4, 0.01);
            }
            if (auraTick % 10 == 0) ring(p.getLocation(), c, 1.1); // lingkaran di kaki
        }
        for (UUID u : new ArrayList<>(orbit.keySet())) if (!orbiting.contains(u)) clearOrbit(u);
    }

    private Particle auraAccent(Soul so) {
        return switch (so) {
            case DETERMINATION -> Particle.FLAME;
            case BRAVERY -> Particle.SMALL_FLAME;
            case JUSTICE -> Particle.WAX_ON;
            case KINDNESS -> Particle.HAPPY_VILLAGER;
            case PATIENCE -> Particle.SNOWFLAKE;
            case INTEGRITY -> Particle.ENCHANT;
            case HOPE -> Particle.END_ROD;
            case EMPATHY -> Particle.HEART;
            case MONSTER -> Particle.SOUL;
            case SACRIFICE -> Particle.CRIMSON_SPORE;
            case PERSEVERANCE -> Particle.WITCH;
        };
    }

    // efek selama senjata jiwa dipegang, hilang beberapa detik setelah disimpan
    private void holdBuff(Player p, Soul so) {
        switch (so) {
            case DETERMINATION -> buff(p, PotionEffectType.FIRE_RESISTANCE, 0);
            case BRAVERY -> buff(p, PotionEffectType.STRENGTH, 0);
            case JUSTICE -> buff(p, PotionEffectType.SPEED, 0);
            case KINDNESS -> { if (!p.hasPotionEffect(PotionEffectType.REGENERATION)) effect(p, PotionEffectType.REGENERATION, 5, 0); }
            case PATIENCE, SACRIFICE -> buff(p, PotionEffectType.RESISTANCE, 0);
            case INTEGRITY -> buff(p, PotionEffectType.JUMP_BOOST, 0);
            case PERSEVERANCE -> buff(p, PotionEffectType.HASTE, 0);
            case HOPE -> p.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, 260, 0, true, false, true));
            case EMPATHY -> {
                for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), 8))
                    if ((o == p || friend(p, o)) && !downed.containsKey(o.getUniqueId())
                            && !o.hasPotionEffect(PotionEffectType.REGENERATION)) effect(o, PotionEffectType.REGENERATION, 5, 0);
            }
            default -> { }
        }
    }

    private String holdText(Soul so) {
        return switch (so) {
            case DETERMINATION -> "Fire Resistance";
            case BRAVERY -> "Strength";
            case JUSTICE -> "Speed";
            case KINDNESS -> "Regeneration";
            case PATIENCE, SACRIFICE -> "Resistance";
            case INTEGRITY -> "Jump Boost";
            case PERSEVERANCE -> "Haste";
            case HOPE -> "Night Vision";
            case EMPATHY -> "Regeneration untukmu dan teman";
            case MONSTER -> "-";
        };
    }

    // Efek pembuka tiap skill senjata
    private void flourish(Player p, Soul so, String name) {
        magicCircle(p.getLocation(), so.color);
        helix(p, so.color);
        for (int i = 1; i <= 4; i++) {
            double radius = i * 1.4;
            later(i * 2L, () -> ring(p.getLocation(), so.color, radius));
        }
        Particle accent = switch (so) {
            case DETERMINATION -> Particle.LAVA;
            case BRAVERY -> Particle.FLAME;
            case JUSTICE -> Particle.WAX_ON;
            case KINDNESS -> Particle.HAPPY_VILLAGER;
            case PATIENCE -> Particle.SNOWFLAKE;
            case INTEGRITY -> Particle.ENCHANT;
            case HOPE -> Particle.END_ROD;
            case EMPATHY -> Particle.HEART;
            case MONSTER -> Particle.END_ROD;
            case SACRIFICE -> Particle.CRIMSON_SPORE;
            case PERSEVERANCE -> Particle.WITCH;
        };
        World w = p.getWorld();
        w.spawnParticle(accent, p.getLocation().add(0, 1, 0), 45, 1, 0.7, 1, 0.08);
        w.spawnParticle(Particle.END_ROD, p.getLocation().add(0, 1, 0), 25, 0.2, 0.4, 0.2, 0.18);
        p.showTitle(Title.title(Component.empty(), gradient("✦ " + name + " ✦", so.color),
                Title.Times.times(java.time.Duration.ZERO, java.time.Duration.ofMillis(900), java.time.Duration.ofMillis(300))));
        sfx(p, 0, Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 1f, 0.6f);
        sfx(p, 1, Sound.ENTITY_WITHER_SHOOT, 0.35f, 1.5f);
        sfx(p, 4, Sound.ENTITY_LIGHTNING_BOLT_IMPACT, 0.7f, 1.3f);
        sfx(p, 7, Sound.BLOCK_BELL_RESONATE, 0.8f, 1.4f);
        sfx(p, 10, Sound.ENTITY_FIREWORK_ROCKET_LARGE_BLAST, 0.8f, 0.9f);
    }

    private void soulSfx(Player p, Soul so) {
        Sound[] set = switch (so) {
            case DETERMINATION -> new Sound[]{Sound.ENTITY_WARDEN_HEARTBEAT, Sound.BLOCK_RESPAWN_ANCHOR_CHARGE, Sound.ENTITY_LIGHTNING_BOLT_IMPACT};
            case BRAVERY -> new Sound[]{Sound.ENTITY_RAVAGER_ROAR, Sound.ITEM_FIRECHARGE_USE, Sound.ENTITY_PLAYER_ATTACK_CRIT};
            case JUSTICE -> new Sound[]{Sound.BLOCK_BELL_USE, Sound.ITEM_TRIDENT_THUNDER, Sound.ENTITY_ARROW_HIT_PLAYER};
            case KINDNESS -> new Sound[]{Sound.BLOCK_BEACON_POWER_SELECT, Sound.BLOCK_AMETHYST_BLOCK_CHIME, Sound.ENTITY_PLAYER_LEVELUP};
            case PATIENCE -> new Sound[]{Sound.BLOCK_GLASS_BREAK, Sound.ENTITY_PLAYER_HURT_FREEZE, Sound.BLOCK_AMETHYST_CLUSTER_BREAK};
            case INTEGRITY -> new Sound[]{Sound.ENTITY_BREEZE_JUMP, Sound.ITEM_TRIDENT_RIPTIDE_3, Sound.ENTITY_GENERIC_EXPLODE};
            case HOPE -> new Sound[]{Sound.BLOCK_BEACON_ACTIVATE, Sound.BLOCK_AMETHYST_BLOCK_CHIME, Sound.ENTITY_PLAYER_LEVELUP};
            case EMPATHY -> new Sound[]{Sound.BLOCK_AMETHYST_BLOCK_CHIME, Sound.BLOCK_BEACON_POWER_SELECT, Sound.ENTITY_ALLAY_AMBIENT_WITH_ITEM};
            case MONSTER -> new Sound[]{Sound.ENTITY_WARDEN_HEARTBEAT, Sound.ENTITY_ENDERMAN_STARE, Sound.ENTITY_WITHER_AMBIENT};
            case SACRIFICE -> new Sound[]{Sound.ENTITY_WARDEN_HEARTBEAT, Sound.BLOCK_RESPAWN_ANCHOR_DEPLETE, Sound.ITEM_TOTEM_USE};
            case PERSEVERANCE -> new Sound[]{Sound.BLOCK_CHAIN_BREAK, Sound.ENTITY_EVOKER_CAST_SPELL, Sound.ENTITY_SPIDER_AMBIENT};
        };
        for (int i = 0; i < set.length; i++) sfx(p, i * 4L, set[i], so == Soul.INTEGRITY && i == 2 ? 0.4f : 0.9f, 1f + i * 0.15f);
        sfx(p, 12, Sound.BLOCK_BEACON_POWER_SELECT, 0.7f, 1.4f);
        sfx(p, 14, Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, 0.5f, 1.2f);
    }

    private void vfx(Player p, Soul so) {
        sfx(p, 0, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 0.7f);
        sfx(p, 0, Sound.ITEM_TRIDENT_THROW, 0.8f, 1.3f);
        sfx(p, 2, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.9f, 0.8f);
        sfx(p, 4, Sound.ITEM_TRIDENT_RIPTIDE_3, 0.7f, 1f);
        sfx(p, 6, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 0.8f, 0.8f);
        sfx(p, 10, Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, 0.6f, 1.1f);
        // roll: 0 mendatar, 90/-90 tegak (atas-bawah / bawah-atas), lainnya diagonal
        switch (so) {
            case DETERMINATION -> {
                cutAt(p, so, 0, 45, 3f);
                cutAt(p, so, 3, -45, 3f);
                later(7, () -> slash(p, so, 1.5, 1.6, 90, 4f, 1.0, 12));
                sfx(p, 0, Sound.ENTITY_WARDEN_SONIC_BOOM, 0.6f, 1.3f);
                sfx(p, 7, Sound.ENTITY_GENERIC_EXPLODE, 0.6f, 0.7f);
                sfx(p, 9, Sound.ENTITY_LIGHTNING_BOLT_IMPACT, 0.6f, 0.6f);
            }
            case BRAVERY -> {
                cutAt(p, so, 0, -90, 3f);
                cutAt(p, so, 14, 90, 4.5f);
                cutAt(p, so, 16, 0, 5f);
                sfx(p, 0, Sound.ENTITY_RAVAGER_ROAR, 0.7f, 1.2f);
                sfx(p, 15, Sound.ENTITY_GENERIC_EXPLODE, 1f, 0.7f);
                sfx(p, 15, Sound.ITEM_MACE_SMASH_GROUND_HEAVY, 1f, 0.8f);
            }
            case JUSTICE -> {
                float[] rolls = {90, 30, -30};
                for (int i = 0; i < 3; i++) {
                    float roll = rolls[i];
                    later(i * 3L, () -> slash(p, so, 1, 1.2, roll, 2.5f, 1.1, 10));
                    sfx(p, i * 3L, Sound.ITEM_TRIDENT_RIPTIDE_1, 0.5f, 1.4f + i * 0.2f);
                }
                sfx(p, 9, Sound.ENTITY_LIGHTNING_BOLT_IMPACT, 0.6f, 1.5f);
            }
            case KINDNESS -> {
                cutAt(p, so, 0, 25, 2.5f);
                cutAt(p, so, 4, 155, 2.5f);
                sfx(p, 3, Sound.BLOCK_BEACON_POWER_SELECT, 0.8f, 1.6f);
            }
            case PATIENCE -> {
                sfx(p, 0, Sound.BLOCK_BEACON_POWER_SELECT, 0.8f, 0.6f);
                sfx(p, 10, Sound.ENTITY_WARDEN_HEARTBEAT, 1.5f, 1.2f);
                cutAt(p, so, 20, 45, 4f);
                cutAt(p, so, 20, 135, 4f);
                cutAt(p, so, 23, 0, 5f);
                sfx(p, 20, Sound.BLOCK_GLASS_BREAK, 1f, 0.7f);
                sfx(p, 20, Sound.ENTITY_PLAYER_HURT_FREEZE, 1f, 0.8f);
            }
            case INTEGRITY -> {
                for (int i = 0; i < 3; i++) {
                    later(i * 12L, () -> {
                        slash(p, so, 0, 1.0, 0, 4f, 0, 8);
                        turn = 180;
                        slash(p, so, 0, 1.0, 0, 4f, 0, 8);
                        turn = 0;
                    });
                    sfx(p, i * 12L, Sound.BLOCK_ENCHANTMENT_TABLE_USE, 1f, 0.8f + i * 0.3f);
                    sfx(p, i * 12L, Sound.ENTITY_EVOKER_CAST_SPELL, 0.6f, 1.2f);
                }
            }
            case HOPE -> {
                slash(p, so, 1.5, 1.4, 0, 3f, 1.6, 14);
                slash(p, so, 1.5, 1.4, 90, 3f, 1.6, 14);
                sfx(p, 2, Sound.BLOCK_BEACON_ACTIVATE, 1f, 1.6f);
            }
            case EMPATHY -> {
                cutAt(p, so, 0, 25, 3.5f);
                cutAt(p, so, 5, 155, 3.5f);
                sfx(p, 0, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 0.8f);
                sfx(p, 5, Sound.BLOCK_BEACON_POWER_SELECT, 0.8f, 1.5f);
            }
            case SACRIFICE -> {
                cutAt(p, so, 14, 90, 4.5f);
                cutAt(p, so, 16, 0, 5f);
                sfx(p, 15, Sound.ITEM_MACE_SMASH_GROUND_HEAVY, 1f, 0.7f);
                sfx(p, 0, Sound.ENTITY_WARDEN_HEARTBEAT, 2f, 0.7f);
                sfx(p, 3, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 0.6f);
            }
            case PERSEVERANCE -> {
                cutAt(p, so, 0, 45, 3.5f);
                cutAt(p, so, 2, 135, 3.5f);
                cutAt(p, so, 12, -45, 4f);
                cutAt(p, so, 14, -135, 4f);
                sfx(p, 0, Sound.ITEM_TRIDENT_THROW, 1f, 1.5f);
                sfx(p, 12, Sound.BLOCK_CHAIN_BREAK, 1f, 0.6f);
            }
        }
    }

    // tebasan diam di depan badan dengan kemiringan tertentu
    private void cutAt(Player p, Soul so, long delay, float roll, float radius) {
        later(delay, () -> slash(p, so, 0.4, 1.2, roll, radius, 0, 7));
    }

    private final Map<UUID, Integer> combo = new HashMap<>();

    @EventHandler
    public void swingVfx(io.papermc.paper.event.player.PlayerArmSwingEvent e) { // combo klik kiri 1-2-3
        Player p = e.getPlayer();
        String w = id(p.getInventory().getItemInMainHand());
        if (e.getHand() != EquipmentSlot.HAND || w == null || !isWeapon(w) || w.equals("patience_bow") || w.equals("hope_blade") || !owns(p, w)) return;
        if (downed.containsKey(p.getUniqueId()) || p.getTargetBlockExact(4) != null) return; // diam saat menambang
        long now = System.currentTimeMillis(), last = lastSwing.getOrDefault(p.getUniqueId(), 0L);
        if (now - last < 450) return;
        lastSwing.put(p.getUniqueId(), now);
        int step = now - last > 1500 ? 0 : (combo.getOrDefault(p.getUniqueId(), -1) + 1) % 3;
        combo.put(p.getUniqueId(), step);
        if (awakened(p)) { awakenSwing(p, soul(p), now); return; }
        if (step == 2 && soul(p) == Soul.MONSTER && (w.equals("asgore_trident") || w.equals("undyne_spear")))
            monsterBreak(p, inFront(p, 2.5).add(0, 1, 0), 1);
        if (step == 2 && soul(p) == Soul.MONSTER && (w.equals("asgore_trident") || w.equals("undyne_spear")))
            p.getWorld().spawnParticle(w.equals("asgore_trident") ? Particle.FLAME : Particle.SOUL_FIRE_FLAME, inFront(p, 2.5).add(0, 1, 0), 30, 0.6, 0.4, 0.6, 0.08);
        if (w.equals("asgore_trident") || w.equals("undyne_spear"))
            slash(p, w.startsWith("asgore") ? "asgore" : "undyne", soul(p), 0.3, 1.2, step == 0 ? 40 : step == 1 ? -220 : 90, step == 2 ? 4f : 3.2f, 0, 6);
        else slash(p, soul(p), 0.3, 1.2, step == 0 ? 40 : step == 1 ? -220 : 90, step == 2 ? 2.8f : 2.2f, 0, 5);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.5f, 1.1f + step * 0.2f);
    }

    // ---------- Patience Bow ----------
    private final Map<UUID, Long> drawStart = new HashMap<>();

    @EventHandler(ignoreCancelled = true)
    public void frostShoot(EntityShootBowEvent e) {
        if (e.getEntity() instanceof Player h && "hope_blade".equals(id(e.getBow())) && owns(h, "hope_blade")
                && e.getProjectile() instanceof AbstractArrow light) {
            light.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, "light");
            light.setVelocity(light.getVelocity().multiply(1.25)); // lebih cepat dan lebih sakit
            sfx(h, 0, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.5f);
            beam(light, 0);
            return;
        }
        if (!(e.getEntity() instanceof Player p) || !"patience_bow".equals(id(e.getBow())) || !owns(p, "patience_bow")) return;
        Long start = drawStart.remove(p.getUniqueId());
        if (e.getForce() < 0.95f || !(e.getProjectile() instanceof AbstractArrow ar)) return; // harus tarik penuh
        boolean charged = start != null && System.currentTimeMillis() - start >= 2500 && left(p, "charged") == 0;
        if (charged) {
            cooldown(p, "charged", reduced(p, 10));
            flourish(p, Soul.PATIENCE, "Frozen Shot");
            ar.setVelocity(ar.getVelocity().multiply(1.3));
            sfx(p, 0, Sound.ENTITY_WARDEN_SONIC_BOOM, 0.5f, 1.8f);
            sfx(p, 2, Sound.ITEM_TRIDENT_RIPTIDE_3, 0.8f, 1.4f);
            slash(p, Soul.PATIENCE, 1.2, 1.3, 90, 2f, 0.6, 6);
        }
        sfx(p, 0, Sound.BLOCK_GLASS_BREAK, 0.6f, 1.6f);
        frost(ar, charged ? "charged" : "frost");
    }

    private void beam(AbstractArrow ar, int tick) { // jejak cahaya panah Hope
        if (!ar.isValid() || ar.isInBlock() || tick > 100) return;
        dot(ar.getLocation(), Soul.HOPE.color, 1.6f);
        ar.getWorld().spawnParticle(Particle.END_ROD, ar.getLocation(), 1, 0.05, 0.05, 0.05, 0.01);
        later(1, () -> beam(ar, tick + 1));
    }

    // tandai panah dan beri jejak es
    private void frost(AbstractArrow ar, String tag) {
        ar.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, tag);
        trail(ar, tag.equals("charged"), 0);
    }

    private void trail(AbstractArrow ar, boolean charged, int tick) {
        if (!ar.isValid() || ar.isInBlock() || tick > 100) return;
        ar.getWorld().spawnParticle(Particle.SNOWFLAKE, ar.getLocation(), charged ? 8 : 2, 0.1, 0.1, 0.1, 0.01);
        dot(ar.getLocation(), Soul.PATIENCE.color, charged ? 2f : 1f);
        if (charged) ar.getWorld().spawnParticle(Particle.END_ROD, ar.getLocation(), 2, 0.15, 0.15, 0.15, 0.02);
        later(1, () -> trail(ar, charged, tick + 1));
    }

    @EventHandler
    public void lightHit(ProjectileHitEvent e) { // panah Hope meledak jadi cahaya
        if (!(e.getEntity() instanceof AbstractArrow ar) || !(ar.getShooter() instanceof Player p)) return;
        if (!"light".equals(ar.getPersistentDataContainer().get(itemKey, PersistentDataType.STRING))) return;
        Location at = ar.getLocation();
        shatter(at, Soul.HOPE, 8);
        ring(at, Soul.HOPE.color, 5);
        at.getWorld().spawnParticle(Particle.END_ROD, at, 40, 0.3, 0.3, 0.3, 0.2);
        at.getWorld().playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 1.5f);
        at.getWorld().playSound(at, Sound.BLOCK_BEACON_POWER_SELECT, 0.8f, 1.8f);
        for (LivingEntity le : at.getNearbyLivingEntities(5)) {
            if (le == p || le == e.getHitEntity() || le instanceof ArmorStand) continue;
            if (le instanceof Player o && (friend(p, o) || downed.containsKey(o.getUniqueId()))) continue;
            le.damage(10 * power(p), p);
            le.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 60, 0));
        }
    }

    @EventHandler
    public void frostHit(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof AbstractArrow ar) || !(ar.getShooter() instanceof Player p)) return;
        if (!"charged".equals(ar.getPersistentDataContainer().get(itemKey, PersistentDataType.STRING))) return;
        Location at = ar.getLocation();
        shatter(at, Soul.PATIENCE, 16);
        ring(at, Soul.PATIENCE.color, 6);
        at.getWorld().playSound(at, Sound.BLOCK_GLASS_BREAK, 1.2f, 0.6f);
        at.getWorld().playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 1.4f);
        for (LivingEntity le : at.getNearbyLivingEntities(6)) {
            if (le == p || le == e.getHitEntity()) continue;
            if (le instanceof Player o && (friend(p, o) || downed.containsKey(o.getUniqueId()))) continue;
            le.damage(10 * power(p), p);
            le.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 3));
        }
    }

    @EventHandler
    public void volleyClick(PlayerInteractEvent e) {
        if (e.getHand() == EquipmentSlot.HAND && e.getAction().isLeftClick() && "patience_bow".equals(id(e.getItem())))
            volley(e.getPlayer());
        if (e.getHand() == EquipmentSlot.HAND && e.getAction().isLeftClick() && "hope_blade".equals(id(e.getItem()))
                && !downed.containsKey(e.getPlayer().getUniqueId()))
            slashSkill(e.getPlayer(), "hope_blade");
    }

    private void volley(Player p) {
        if (!owns(p, "patience_bow") || downed.containsKey(p.getUniqueId())) return;
        if (left(p, "blade") > 0) { msg(p, "Frost Volley siap dalam " + left(p, "blade") + " detik"); return; }
        cooldown(p, "blade", reduced(p, 18));
        flourish(p, Soul.PATIENCE, awakened(p) ? "Absolute Zero" : "Frost Volley");
        if (awakened(p)) later(10, () -> awakenBurst(p, Soul.PATIENCE));
        Vector look = p.getEyeLocation().getDirection();
        int spread = awakened(p) ? 5 : 2; // awakening: 11 panah
        for (int i = -spread; i <= spread; i++) {
            Arrow ar = p.launchProjectile(Arrow.class, look.clone().rotateAroundY(Math.toRadians(i * 8)).multiply(2.4));
            ar.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
            frost(ar, "frost");
        }
        slash(p, Soul.PATIENCE, 1, 1.2, 0, 3f, 0.4, 7);
        sfx(p, 0, Sound.ENTITY_ARROW_SHOOT, 1f, 0.7f);
        sfx(p, 2, Sound.BLOCK_GLASS_BREAK, 1f, 0.8f);
        sfx(p, 4, Sound.BLOCK_AMETHYST_CLUSTER_BREAK, 1f, 1.2f);
    }

    // ---------- HP bar & panduan ----------
    private final Map<UUID, net.kyori.adventure.bossbar.BossBar> bars = new HashMap<>();

    // Hati jiwa digambar di posisi hati vanilla (yang dibuat transparan oleh texture pack)
    private void hud() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            belowName(p);
            skillBar(p);
            if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) continue;
            Soul so = rolling.contains(p.getUniqueId()) ? null : soul(p);
            char full = so == null ? '\uE011' : so.glyph; // abu-abu kalau belum punya jiwa
            int total = Math.min(20, (int) Math.ceil(p.getAttribute(Attribute.MAX_HEALTH).getValue() / 2));
            int hearts = Math.min(10, total);
            int hp = (int) Math.ceil(p.getHealth());
            StringBuilder bar = new StringBuilder("\uE100"); // geser ke kiri 91 piksel
            for (int i = 0; i < hearts; i++) {
                bar.append(hp >= i * 2 + 2 ? full : hp == i * 2 + 1 ? (char) (full + 0x20) : '\uE010');
                bar.append('\uE101'); // rapatkan jarak antar hati
            }
            if (total > 10) { // baris kedua di atasnya
                bar.append('\uE102'); // kembali ke kiri
                for (int i = 10; i < total; i++) {
                    char c = hp >= i * 2 + 2 ? full : hp == i * 2 + 1 ? (char) (full + 0x20) : '\uE010';
                    bar.append((char) (c + 0x300)).append('\uE101');
                }
            }
            bar.append((char) (0xE110 + (total > 10 ? total - 10 : total))); // total lebar jadi nol
            p.sendActionBar(Component.text(bar.toString(), NamedTextColor.WHITE).font(Key.key("tridente", "hud_bar"))
                    .shadowColor(net.kyori.adventure.text.format.ShadowColor.none()));
            // petunjuk saat membidik pemain knock
            if (!downed.containsKey(p.getUniqueId()) && p.getTargetEntity(4) instanceof Player t
                    && downed.containsKey(t.getUniqueId())) {
                subtitle(p, Component.text()
                        .append(Component.text("Shift + Klik Kiri: EKSEKUSI", NamedTextColor.RED))
                        .append(Component.text("  |  ", NamedTextColor.GRAY))
                        .append(Component.text("Shift + Klik Kanan: AMPUNI", NamedTextColor.GREEN)).build());
            }
        }
    }

    private void subtitle(Player p, Component text) {
        p.showTitle(Title.title(Component.empty(), text, Title.Times.times(java.time.Duration.ZERO,
                java.time.Duration.ofMillis(500), java.time.Duration.ZERO)));
    }

    // Cooldown skill tampil sebagai bar di atas layar, hanya saat sedang jeda
    private void skillBar(Player p) {
        Soul so = soul(p);
        String text = null;
        if (so != null && !rolling.contains(p.getUniqueId())) {
            if (num(p, "cracks") >= 3) text = "Jiwa RETAK";
            else {
                long skill = left(p, so == Soul.DETERMINATION ? "refuse" : so == Soul.MONSTER ? "second" : "skill");
                long blade = left(p, so == Soul.KINDNESS ? "heal" : "blade");
                if (skill > 0) text = (so == Soul.DETERMINATION ? "Refuse " : so == Soul.MONSTER ? "Skill 2 " : "Skill jiwa ") + skill + "s";
                if (blade > 0) text = (text == null ? "" : text + "  |  ") + "Senjata " + blade + "s";
            }
        }
        var bar = bars.get(p.getUniqueId());
        if (text == null) {
            if (bar != null) { p.hideBossBar(bar); bars.remove(p.getUniqueId()); }
            return;
        }
        if (bar == null) {
            bar = net.kyori.adventure.bossbar.BossBar.bossBar(Component.empty(), 1f,
                    net.kyori.adventure.bossbar.BossBar.Color.WHITE, net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS);
            bars.put(p.getUniqueId(), bar);
        }
        bar.name(Component.text(text, net.kyori.adventure.text.format.TextColor.color(so.color.asRGB())));
        p.showBossBar(bar);
    }

    @EventHandler public void forgetBar(PlayerQuitEvent e) { bars.remove(e.getPlayer().getUniqueId()); }

    private String about(Soul so) {
        return switch (so) {
            case DETERMINATION -> "Pasif: Regen saat HP rendah.\nRefuse: selamat dari pukulan mematikan.\n/soul save: kembali ke posisi dan HP semula.";
            case BRAVERY -> "Pasif: Strength saat HP rendah.\nCharge: dash menerjang musuh.\nCocok untuk petarung dekat.";
            case JUSTICE -> "Pasif: +15% damage pedang ke musuh yang menyala.\nJudgment: musuh menyala.\nCocok untuk pemburu target.";
            case KINDNESS -> "Pasif: lapar lebih lambat.\nBarrier: perisai dan heal untukmu dan teman.\nCocok untuk support.";
            case PATIENCE -> "Pasif: damage naik setelah sneak.\nStill: musuh melambat.\nCocok untuk penyergap.";
            case INTEGRITY -> "Pasif: tanpa fall damage.\nLeap: lompat tinggi.\nCocok untuk mobilitas.";
            case HOPE -> "Pasif: Absorption saat HP rendah.\nLight: hapus efek buruk dan Regen untukmu dan teman.\nCocok untuk penyelamat tim.";
            case EMPATHY -> "Pasif: Resistance saat ada teman sekarat di dekatmu.\nCalm: musuh sekitar lemah dan lambat.\nCocok untuk penenang tim.";
            case MONSTER -> "Pasif: Speed, pulih setelah membunuh.\nDread 3+: Strength.\nHope 3+: Resistance.\nHanya yang lebih tinggi yang aktif.";
            case SACRIFICE -> "Pasif: Resistance saat HP rendah.\nOffering: korbankan HP, teman pulih dan kamu dapat Strength.\nCocok untuk pelindung nekat.";
            case PERSEVERANCE -> "Pasif: tahan knockback.\nWeb: jaring musuh.\nCocok untuk menahan lawan.";
        };
    }

    private void guide(Player p) {
        List<Component> pages = new ArrayList<>();
        pages.add(Component.text("TRIDENTE SOUL\n\n/soul roll: dapat jiwa\nKlik kanan: skill pedang\nTangan kosong + Shift+F: skill jiwa\n/soul friend <nama>: teman\n/soul info: status"));
        pages.add(Component.text("LV: naik saat membunuh, turun saat mati. Damage skill naik.\n\nMercy: naik tiap 3 jam damai. Cooldown berkurang."));
        pages.add(Component.text("Retakan: +1 tiap mati. Retakan 3 mengunci jiwa.\n\nFragment: DGD / GEG / DGD\nD diamond, G blok emas, E echo shard."));
        pages.add(Component.text("Kris Shield: NFN / FSF / NHN\n\nHammer of Justice: FSF / NMN / FHF\n\nN netherite ingot, F soul fragment, H soul heart, S shield (perisai) atau nether star (palu), M mace."));
        pages.add(Component.text("Awakening: pakai Pure Soul, item langka dari event.\n\nSenjata: susun tegak Fragment, netherite sword, Fragment."));
        pages.add(Component.text("Mati: LV -1, Mercy -1, max HP -setengah hati. Soul Heart: +setengah hati, maks. 20 hati.\n\nSoul Heart: DGD / GFG / DGD\nD diamond, G golden apple, F soul fragment."));
        pages.add(Component.text("Knock\n\nJongkok + klik kiri: eksekusi\nJongkok + klik kanan: ampuni"));
        for (Weapon w : WEAPONS) {
            pages.add(Component.text(w.soul().title + "\n\n" + about(w.soul())));
            pages.add(Component.text(w.name() + "\n\n" + skillText(w)));
            pages.add(Component.text(w.name() + "\n\nBonus: " + w.info() + "\n\nCraft: Fragment, Netherite Sword, Fragment (tegak). Hanya jiwa " + w.soul().title + "."));
        }
        p.openBook(net.kyori.adventure.inventory.Book.book(Component.text("Panduan"), Component.text("Tridente"), pages));
    }

    // ---------- commands ----------
    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        String sub = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("route")) {
            if (a.length > 2 && a[1].equalsIgnoreCase("reset")) {
                Player t = Bukkit.getPlayerExact(a[2]);
                if (!s.isOp() || t == null) { s.sendMessage("Khusus admin: /soul route reset <pemain online>"); return true; }
                set(t, "route", null); save(); openRoute(t);
                s.sendMessage("Rute " + t.getName() + " direset.");
            } else if (s instanceof Player me) {
                if (!route(me).isEmpty()) msg(me, "Rutemu: " + route(me).toUpperCase(Locale.ROOT));
                else if (a.length > 1) chooseRoute(me, a[1].toLowerCase(Locale.ROOT));
                else openRoute(me);
            }
            return true;
        }
        if (sub.equals("set")) {
            if (!s.isOp() || a.length < 3) { s.sendMessage("Khusus admin: /soul set <pemain> <jiwa>"); return true; }
            Player t = Bukkit.getPlayerExact(a[1]);
            Soul found = Arrays.stream(Soul.values()).filter(x -> x.name().equalsIgnoreCase(a[2])).findFirst().orElse(null);
            if (t == null || found == null) { s.sendMessage("Pemain atau jiwa tidak ditemukan."); return true; }
            set(t, "soul", found.name()); set(t, "awakened", false); refresh(t); save();
            if (found == Soul.MONSTER) {
                card(t, found, "✦ MONSTER SOUL ✦", 200, 4000, 800);
                soulSfx(t, found);
                magicCircle(t.getLocation(), found.color);
                Bukkit.broadcast(gradient("✦ " + t.getName() + " telah menerima MONSTER SOUL ✦", found.color));
                explain(t, found);
            }
            s.sendMessage("Selesai.");
            return true;
        }
        if (sub.equals("reset")) {
            if (!s.isOp() || a.length < 2) { s.sendMessage("Khusus admin: /soul reset <pemain> [total]"); return true; }
            Player t = Bukkit.getPlayerExact(a[1]);
            if (t == null) { s.sendMessage("Pemain harus online."); return true; }
            if (rolling.contains(t.getUniqueId())) { s.sendMessage("Tunggu animasi roll selesai."); return true; }
            if (a.length > 2 && a[2].equalsIgnoreCase("total")) data.set(t.getUniqueId().toString(), null);
            else { set(t, "soul", null); set(t, "awakened", null); set(t, "cracks", null); set(t, "lost", null); set(t, "crafted", null); set(t, "cd", null); }
            refresh(t); save();
            msg(t, "Jiwamu direset. Ketik /soul roll");
            s.sendMessage("Jiwa " + t.getName() + " direset.");
            return true;
        }
        if (sub.equals("roll") && a.length > 1 && a[1].equalsIgnoreCase("all")) {
            if (!s.isOp()) { s.sendMessage("Khusus admin."); return true; }
            rollAll(s);
            return true;
        }
        if (sub.equals("give")) {
            give(s, a);
            return true;
        }
        if (sub.equals("pure")) {
            Soul so = a.length > 2 && a[1].equalsIgnoreCase("reset")
                    ? Arrays.stream(Soul.values()).filter(x -> x.name().equalsIgnoreCase(a[2])).findFirst().orElse(null) : null;
            if (!s.isOp() || so == null) { s.sendMessage("Khusus admin: /soul pure reset <jiwa>"); return true; }
            for (String k : data.getKeys(false))
                if (so.name().equals(data.getString(k + ".soul"))) data.set(k + ".awakened", null);
            save();
            s.sendMessage("Awakening semua pemain berjiwa " + so.title + " dicabut.");
            return true;
        }
        if (sub.equals("guarantee")) {
            if (!s.isOp()) { s.sendMessage("Khusus admin."); return true; }
            var t = a.length > 2 ? Bukkit.getOfflinePlayerIfCached(a[1]) : null;
            Soul want = a.length > 2 ? Arrays.stream(Soul.values()).filter(x -> x.name().equalsIgnoreCase(a[2])).findFirst().orElse(null) : null;
            if (want == Soul.MONSTER) { s.sendMessage("Monster Soul tidak bisa lewat roll, pakai /soul set."); return true; }
            if (t == null || (want == null && !a[2].equalsIgnoreCase("off"))) {
                s.sendMessage("/soul guarantee <pemain> <jiwa|off> (pemain harus pernah join)");
                return true;
            }
            data.set(t.getUniqueId() + ".fate", want == null ? null : want.name());
            save();
            s.sendMessage(want == null ? "Jaminan dihapus." : a[1] + " pasti dapat " + want.title + " di roll berikutnya (100%).");
            if (data.contains(t.getUniqueId() + ".soul")) s.sendMessage("Dia sudah punya jiwa: pakai /soul reset dulu.");
            return true;
        }
        if (!(s instanceof Player p)) return true;
        switch (sub) {
            case "roll" -> roll(p);
            case "info" -> {
                Soul so = soul(p);
                if (so == null) msg(p, "Belum punya jiwa. Ketik /soul roll");
                else msg(p, so.title + " | Rute " + (route(p).isEmpty() ? "belum dipilih" : route(p)) + " | " + lvName(p) + " " + num(p, "lv") + " | " + mercyName(p) + " " + num(p, "mercy")
                        + " | Retakan " + num(p, "cracks") + "/3 | Awakening " + (awakened(p) ? "ya" : "belum") + (num(p, "cracks") >= 3 ? " | TERKUNCI (retak)" : "") + " | Max HP " + (20 - num(p, "lost")) / 2.0 + " hati");
                if (so != null) explain(p, so);
            }
            case "list" -> { for (Soul so : ROLLABLE) msg(p, so.title + " " + so.weight + "%"); }
            case "save" -> rewind(p);
            case "team" -> teamCommand(p, a);
            case "guide" -> guide(p);
            case "friend" -> {
                Player t = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : null;
                if (t == null || t == p) { msg(p, "/soul friend <pemain online>"); return true; }
                List<String> list = data.getStringList(path(p, "friends"));
                String u = t.getUniqueId().toString();
                boolean removed = list.remove(u);
                if (!removed) list.add(u);
                set(p, "friends", list); save();
                msg(p, t.getName() + (removed ? " dihapus dari teman." : " ditambahkan sebagai teman."));
            }
            default -> msg(p, "/soul roll, guide, info, list, save, friend <nama>, team");
        }
        return true;
    }

    // ---------- tim ----------
    private final Map<UUID, String> invites = new HashMap<>();
    private final Map<UUID, Long> inviteUntil = new HashMap<>();
    private static final Map<String, NamedTextColor> COLORS = new LinkedHashMap<>();
    static {
        for (String[] c : new String[][]{{"merah", "red"}, {"oranye", "gold"}, {"kuning", "yellow"}, {"hijau", "green"},
                {"toska", "dark_aqua"}, {"biru", "blue"}, {"birumuda", "aqua"}, {"ungu", "dark_purple"}, {"pink", "light_purple"},
                {"putih", "white"}, {"abu", "gray"}, {"hitam", "black"}})
            COLORS.put(c[0], NamedTextColor.NAMES.value(c[1]));
    }

    private String teamOf(Player p) {
        String id = data.getString(path(p, "team"));
        return id != null && data.contains("teams." + id) ? id : null;
    }
    private String teamName(String id) { return data.getString("teams." + id + ".name", "?"); }
    private NamedTextColor teamColor(String id) {
        return COLORS.getOrDefault(data.getString("teams." + id + ".color", "putih"), NamedTextColor.WHITE);
    }
    private String findTeam(String name) {
        var all = data.getConfigurationSection("teams");
        if (all != null)
            for (String id : all.getKeys(false))
                if (teamName(id).equalsIgnoreCase(name)) return id;
        return null;
    }
    private boolean badName(Player p, String name) {
        if (!name.matches("[A-Za-z0-9_]{2,16}")) { msg(p, "Nama tim 2-16 huruf/angka tanpa spasi."); return true; }
        return false;
    }

    // Nametag dan tab: NamaTim [NamaPemain]. LV 4-5 tetap bernama merah.
    private void nametag(Player p) {
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        String id = teamOf(p);
        boolean red = num(p, "lv") >= 4;
        String key = id == null ? (red ? "tridente_red" : null) : "sm_" + id + (red ? "_r" : "");
        Team now = board.getEntryTeam(p.getName());
        if (key == null) {
            if (now != null && (now.getName().startsWith("sm_") || now.getName().equals("tridente_red"))) now.removeEntry(p.getName());
            return;
        }
        Team team = board.getTeam(key);
        if (team == null) team = board.registerNewTeam(key);
        if (id != null) {
            NamedTextColor c = teamColor(id);
            team.prefix(Component.text(teamName(id) + " [", c));
            team.suffix(Component.text("]", c));
            team.color(red ? NamedTextColor.RED : c);
        } else {
            team.color(NamedTextColor.RED);
        }
        team.addEntry(p.getName());
    }

    private void updateTags() { Bukkit.getOnlinePlayers().forEach(this::nametag); }

    private void dropTeamBoards(String id) {
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        for (String key : new String[]{"sm_" + id, "sm_" + id + "_r"}) {
            Team t = board.getTeam(key);
            if (t != null) t.unregister();
        }
    }

    private void tellTeam(String id, String text) {
        for (Player o : Bukkit.getOnlinePlayers()) if (id.equals(teamOf(o))) msg(o, text);
    }

    private void removeMember(String id, String uuid) {
        List<String> members = data.getStringList("teams." + id + ".members");
        members.remove(uuid);
        data.set(uuid + ".team", null);
        String name = Bukkit.getOfflinePlayer(UUID.fromString(uuid)).getName();
        if (name != null) {
            Team t = Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(name);
            if (t != null && t.getName().startsWith("sm_")) t.removeEntry(name);
        }
        if (members.isEmpty()) {
            dropTeamBoards(id);
            data.set("teams." + id, null);
        } else {
            data.set("teams." + id + ".members", members);
            if (uuid.equals(data.getString("teams." + id + ".owner"))) data.set("teams." + id + ".owner", members.get(0));
        }
        save();
        updateTags();
    }

    private void teamCommand(Player p, String[] a) {
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
        String arg = a.length > 2 ? a[2] : null;
        String id = teamOf(p);
        String me = p.getUniqueId().toString();
        boolean owner = id != null && me.equals(data.getString("teams." + id + ".owner"));
        switch (sub) {
            case "create" -> {
                if (id != null) { msg(p, "Keluar dari timmu dulu: /soul team leave"); return; }
                if (arg == null || badName(p, arg)) { msg(p, "/soul team create <nama>"); return; }
                if (findTeam(arg) != null) { msg(p, "Nama tim sudah dipakai."); return; }
                String fresh = UUID.randomUUID().toString().substring(0, 8);
                data.set("teams." + fresh + ".name", arg);
                data.set("teams." + fresh + ".color", "putih");
                data.set("teams." + fresh + ".owner", me);
                data.set("teams." + fresh + ".members", new ArrayList<>(List.of(me)));
                set(p, "team", fresh);
                save(); updateTags();
                msg(p, "Tim " + arg + " dibuat.");
            }
            case "invite" -> {
                if (!owner) { msg(p, "Hanya ketua tim."); return; }
                Player t = arg == null ? null : Bukkit.getPlayerExact(arg);
                if (t == null || t == p || teamOf(t) != null) { msg(p, "Pemain harus online dan belum punya tim."); return; }
                invites.put(t.getUniqueId(), id);
                inviteUntil.put(t.getUniqueId(), System.currentTimeMillis() + 60_000);
                msg(t, p.getName() + " mengundangmu ke tim " + teamName(id) + ". Ketik /soul team join (60 detik).");
                msg(p, "Undangan dikirim ke " + t.getName());
            }
            case "join" -> {
                String target = invites.get(p.getUniqueId());
                if (id != null || target == null || !data.contains("teams." + target)
                        || inviteUntil.getOrDefault(p.getUniqueId(), 0L) < System.currentTimeMillis()) {
                    msg(p, "Tidak ada undangan yang berlaku."); return;
                }
                List<String> members = data.getStringList("teams." + target + ".members");
                invites.remove(p.getUniqueId());
                members.add(me);
                data.set("teams." + target + ".members", members);
                set(p, "team", target);
                save(); updateTags();
                tellTeam(target, p.getName() + " bergabung ke tim.");
            }
            case "leave" -> {
                if (id == null) { msg(p, "Kamu belum punya tim."); return; }
                tellTeam(id, p.getName() + " keluar dari tim.");
                removeMember(id, me);
            }
            case "kick" -> {
                if (!owner || arg == null) { msg(p, "Hanya ketua: /soul team kick <nama>"); return; }
                for (String u : data.getStringList("teams." + id + ".members")) {
                    String name = Bukkit.getOfflinePlayer(UUID.fromString(u)).getName();
                    if (name != null && name.equalsIgnoreCase(arg) && !u.equals(me)) {
                        tellTeam(id, name + " dikeluarkan dari tim.");
                        removeMember(id, u);
                        return;
                    }
                }
                msg(p, "Anggota tidak ditemukan.");
            }
            case "rename" -> {
                if (!owner || arg == null) { msg(p, "Hanya ketua: /soul team rename <nama>"); return; }
                if (badName(p, arg)) return;
                String used = findTeam(arg);
                if (used != null && !used.equals(id)) { msg(p, "Nama tim sudah dipakai."); return; }
                data.set("teams." + id + ".name", arg);
                save(); updateTags();
                tellTeam(id, "Nama tim sekarang " + arg);
            }
            case "color" -> {
                if (!owner || arg == null || !COLORS.containsKey(arg.toLowerCase(Locale.ROOT))) {
                    msg(p, "Hanya ketua: /soul team color <" + String.join("|", COLORS.keySet()) + ">"); return;
                }
                data.set("teams." + id + ".color", arg.toLowerCase(Locale.ROOT));
                save(); updateTags();
                tellTeam(id, "Warna tim sekarang " + arg.toLowerCase(Locale.ROOT));
            }
            case "info" -> {
                String look = arg == null ? id : findTeam(arg);
                if (look == null) { msg(p, "Tim tidak ditemukan."); return; }
                List<String> members = data.getStringList("teams." + look + ".members");
                p.sendMessage(Component.text("=== Tim " + teamName(look) + " (" + members.size() + " anggota) ===", teamColor(look)));
                for (String u : members) {
                    var off = Bukkit.getOfflinePlayer(UUID.fromString(u));
                    String so = data.getString(u + ".soul");
                    String soulName = so == null ? "belum punya jiwa" : so.charAt(0) + so.substring(1).toLowerCase(Locale.ROOT);
                    boolean monster = "MONSTER".equals(so);
                    p.sendMessage(Component.text((u.equals(data.getString("teams." + look + ".owner")) ? "★ " : "• ")
                            + off.getName() + " - " + soulName + (monster ? " - Dread " : " - LV ") + data.getInt(u + ".lv") + (monster ? ", Hope " : ", Mercy ") + data.getInt(u + ".mercy"),
                            off.isOnline() ? NamedTextColor.GREEN : NamedTextColor.GRAY));
                }
            }
            case "disband" -> {
                if (!owner) { msg(p, "Hanya ketua tim."); return; }
                tellTeam(id, "Tim " + teamName(id) + " dibubarkan.");
                for (String u : new ArrayList<>(data.getStringList("teams." + id + ".members"))) removeMember(id, u);
            }
            default -> msg(p, "/soul team create, invite, join, leave, kick, rename, color, info, disband");
        }
    }

    // Monster Soul memakai nama sendiri: LV = Dread, Mercy = Hope
    private String lvName(Player p) { return soul(p) == Soul.MONSTER ? "Dread" : "LV"; }
    private String mercyName(Player p) { return soul(p) == Soul.MONSTER ? "Hope" : "Mercy"; }

    // ---------- rute: pacifist, normal, genocide ----------
    private final Map<UUID, Long> choosing = new HashMap<>();

    private String route(Player p) { return data.getString(path(p, "route"), ""); }

    @EventHandler public void routeJoin(PlayerJoinEvent e) { // berlaku untuk pemain lama dan baru
        Player p = e.getPlayer();
        later(60, () -> { if (p.isOnline() && route(p).isEmpty()) openRoute(p); });
    }

    // menu chest biasa: tiga hati sesuai rute
    private static final class RouteMenu implements InventoryHolder {
        private Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    private static final Map<Integer, String> ROUTE_SLOTS = Map.of(11, "pacifist", 13, "normal", 15, "genocide");

    private boolean inRouteMenu(Player p) {
        return p.getOpenInventory().getTopInventory().getHolder() instanceof RouteMenu;
    }

    private void openRoute(Player p) {
        if (inRouteMenu(p)) return;
        if (p.isDead() || rolling.contains(p.getUniqueId()) || cinema.contains(p.getUniqueId()) || downed.containsKey(p.getUniqueId())) {
            later(100, () -> { if (p.isOnline() && route(p).isEmpty()) openRoute(p); });
            return;
        }
        choosing.putIfAbsent(p.getUniqueId(), System.currentTimeMillis() + 60_000); // aman 60 detik saat memilih
        RouteMenu menu = new RouteMenu();
        menu.inventory = Bukkit.createInventory(menu, 27, Component.empty()); // tanpa judul, tulisan hanya muncul saat disorot
        ROUTE_SLOTS.forEach((slot, route) -> menu.inventory.setItem(slot, routeHeart(route)));
        p.openInventory(menu.inventory);
    }

    private ItemStack routeHeart(String route) {
        String[] info = switch (route) {
            case "pacifist" -> new String[]{"Jalan pengampunan.", "Resistance, Regen saat terluka,", "cooldown skill -25%, dan", "Mercy naik sendiri 2x lebih cepat."};
            case "genocide" -> new String[]{"Jalan pertumpahan darah.", "Strength, Speed, dan", "damage skill +25%."};
            default -> new String[]{"Jalan seimbang.", "Tanpa buff tambahan."};
        };
        ItemStack it = item("route_" + route, Material.PAPER, route);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text(route.toUpperCase(Locale.ROOT), routeColor(route))
                .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        for (String text : info) lore.add(line(text, NamedTextColor.GRAY));
        lore.add(Component.empty());
        lore.add(line("Klik untuk memilih.", NamedTextColor.YELLOW));
        lore.add(line("Pilihan ini permanen!", NamedTextColor.RED));
        m.lore(lore);
        it.setItemMeta(m);
        return it;
    }

    private TextColor routeColor(String route) {
        return route.equals("pacifist") ? NamedTextColor.GREEN : route.equals("genocide") ? NamedTextColor.RED : NamedTextColor.GOLD;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void routeClick(org.bukkit.event.inventory.InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof RouteMenu)) return;
        e.setCancelled(true); // isi menu dan inventory tidak bisa dipindah
        String route = ROUTE_SLOTS.get(e.getRawSlot());
        if (route == null || !(e.getWhoClicked() instanceof Player p) || !(e.isLeftClick() || e.isRightClick())) return;
        later(1, () -> {
            if (!p.isOnline() || !inRouteMenu(p)) return;
            chooseRoute(p, route);
            p.closeInventory();
        });
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void routeDrag(org.bukkit.event.inventory.InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof RouteMenu) e.setCancelled(true);
    }

    @EventHandler // ditutup sebelum memilih: buka lagi
    public void routeClose(org.bukkit.event.inventory.InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof RouteMenu) || !(e.getPlayer() instanceof Player p)
                || !route(p).isEmpty() || e.getReason() == org.bukkit.event.inventory.InventoryCloseEvent.Reason.DISCONNECT) return;
        long wait = e.getReason() == org.bukkit.event.inventory.InventoryCloseEvent.Reason.PLAYER ? 2 : 100;
        if (isEnabled()) later(wait, () -> { if (p.isOnline() && route(p).isEmpty()) openRoute(p); });
    }

    @EventHandler public void routeQuit(PlayerQuitEvent e) { choosing.remove(e.getPlayer().getUniqueId()); }

    private void chooseRoute(Player p, String route) {
        if (!route(p).isEmpty()) return;
        if (!List.of("pacifist", "normal", "genocide").contains(route)) { msg(p, "/soul route <pacifist|normal|genocide>"); return; }
        set(p, "route", route);
        save();
        choosing.remove(p.getUniqueId());
        routeBuff(p);
        Color c = route.equals("pacifist") ? Color.fromRGB(90, 230, 120) : route.equals("genocide") ? Color.RED : Color.fromRGB(255, 200, 60);
        p.showTitle(Title.title(gradient(route.toUpperCase(Locale.ROOT), c), gradient("Rutemu sudah ditentukan.", c)));
        p.playSound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1, route.equals("genocide") ? 0.6f : 1.2f);
        magicCircle(p.getLocation(), c);
    }

    private void routeBuff(Player p) { // aktif sejak rute dipilih
        if (route(p).equals("pacifist")) {
            buff(p, PotionEffectType.RESISTANCE, 0);
            if (p.getHealth() <= (num(p, "mercy") >= 3 ? 16 : 10) && !p.hasPotionEffect(PotionEffectType.REGENERATION))
                effect(p, PotionEffectType.REGENERATION, 5, 0);
            if (num(p, "mercy") >= 5 && left(p, "bless") == 0) {
                effect(p, PotionEffectType.ABSORPTION, 30, 1);
                cooldown(p, "bless", 90);
            }
        } else if (route(p).equals("genocide")) {
            buff(p, PotionEffectType.STRENGTH, num(p, "lv") >= 3 ? 1 : 0);
            buff(p, PotionEffectType.SPEED, num(p, "lv") >= 5 ? 1 : 0);
        }
    }

    private void buff(Player p, PotionEffectType type, int amp) { // tanpa partikel, ikon tetap tampil
        p.addPotionEffect(new PotionEffect(type, 60, amp, true, false, true));
    }

    private void msg(Player p, String t) { p.sendMessage(Component.text("[Soul] " + t, NamedTextColor.LIGHT_PURPLE)); }

    private void show(Player p, Soul so, String sub) {
        card(p, so, sub, 0, 700, 200);
    }

    // logo jiwa di atas, teks bergradasi di bawahnya
    private void card(Player p, Soul so, String text, long in, long stay, long out) {
        p.showTitle(Title.title(
                Component.text(String.valueOf(so.glyph), NamedTextColor.WHITE).font(Key.key("tridente", "badge")),
                gradient(text, so.color),
                Title.Times.times(java.time.Duration.ofMillis(in), java.time.Duration.ofMillis(stay), java.time.Duration.ofMillis(out))));
    }

    private void roll(Player p) {
        if (soul(p) != null || rolling.contains(p.getUniqueId())) { msg(p, "Kamu sudah punya jiwa."); return; }
        int n = ThreadLocalRandom.current().nextInt(100);
        Soul result = null;
        for (Soul so : Soul.values()) { n -= so.weight; if (n < 0) { result = so; break; } }
        String fate = data.getString(path(p, "fate")); // ditentukan admin
        if (fate != null) { result = Soul.valueOf(fate); set(p, "fate", null); }
        final Soul got = result;
        set(p, "soul", got.name()); save(); // disimpan dulu supaya relog tidak bisa roll ulang
        rolling.add(p.getUniqueId());
        lift(p);
        spawnOrb(p);
        spin(p, p.getLocation().getYaw(), 0);
        p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 320, 0));
        // zoom kamera: slowness bertahap mempersempit FOV di layar pemain
        for (int z = 0; z <= 6; z++) {
            int amp = z;
            later(z * 22L, () -> { if (rolling.contains(p.getUniqueId())) zoom(p, amp); });
        }
        p.playSound(p, Sound.BLOCK_BEACON_ACTIVATE, 1, 0.5f);
        p.playSound(p, Sound.BLOCK_END_PORTAL_SPAWN, 0.3f, 0.5f);
        flash(p, "Jauh di dalam dirimu...", 0);
        flash(p, "sesuatu mulai berdetak.", 30);
        // detak jantung makin lama makin cepat
        for (long beat = 8, gap = 22; beat < 180; beat += gap, gap = Math.max(5, gap - 2))
            later(beat, () -> p.playSound(p, Sound.ENTITY_WARDEN_HEARTBEAT, 1.5f, 1));
        long at = 60;
        for (int i = 0; i < 28; i++) {
            Soul frame = ROLLABLE[i % ROLLABLE.length];
            float pitch = 0.5f + i * 0.05f;
            double radius = 5 - i * 0.15;
            int step = i;
            later(at, () -> {
                if (!p.isOnline()) return;
                show(p, frame, frame.title);
                ItemDisplay orb = orbs.get(p.getUniqueId());
                if (orb != null) orb.setItemStack(orbItem(frame));
                p.getWorld().spawnParticle(Particle.SOUL, p.getLocation(), 6, 0.8, 0.2, 0.8, 0.05);
                p.getWorld().spawnParticle(Particle.ENCHANT, p.getLocation().add(0, 1.5, 0), 30, 0.3, 0.3, 0.3, 1.5);
                p.playSound(p, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.8f, pitch);
                p.playSound(p, Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, pitch);
                p.playSound(p, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 0.8f, pitch);
                ring(p.getLocation(), frame.color, radius); // cincin menyempit ke badan
                epicTick(p, frame.color, step);
                dot(p.getLocation().add(Math.cos(radius * 4) * 1.5, 1.2, Math.sin(radius * 4) * 1.5), frame.color, 2f);
            });
            at += 2 + i * i / 110;
        }
        long end = at;
        // kata-kata yang menggambarkan jiwanya, satu per satu
        String[] traits = traits(got);
        var tint = net.kyori.adventure.text.format.TextColor.color(got.color.asRGB());
        for (int i = 0; i < traits.length; i++) {
            String word = traits[i];
            float pitch = 0.7f + i * 0.3f;
            later(end + 4 + i * 18L, () -> {
                if (!p.isOnline()) return;
                p.showTitle(Title.title(Component.empty(), gradient(word, got.color),
                        Title.Times.times(java.time.Duration.ofMillis(150), java.time.Duration.ofMillis(800), java.time.Duration.ofMillis(100))));
                p.playSound(p, Sound.ENTITY_WARDEN_HEARTBEAT, 2, pitch);
                p.playSound(p, Sound.BLOCK_BELL_RESONATE, 0.7f, pitch);
                ring(p.getLocation(), got.color, 2.5);
            });
        }
        later(end + 40, () -> p.playSound(p, Sound.ENTITY_WARDEN_SONIC_CHARGE, 1, 1));
        later(end + 58, () -> {
            reveal(p, got);
            if (!p.isOnline()) return;
            finale(p, got);
            skyBurst(p, got);
            p.getWorld().strikeLightningEffect(p.getLocation()); // hanya efek, tidak melukai
            p.playSound(p, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 0.6f);
            p.playSound(p, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.4f, 1.3f);
            p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 12, 4, false, false, false)); // hentakan zoom keluar
            for (int i = 1; i <= 3; i++) later(i * 6L, () -> {
                p.getWorld().spawnParticle(Particle.FIREWORK, p.getLocation().add(0, 1.5, 0), 60, 0.5, 0.5, 0.5, 0.2);
                p.playSound(p, Sound.ENTITY_FIREWORK_ROCKET_LARGE_BLAST, 0.8f, 1);
            });
        });
    }

    private void epicTick(Player p, Color c, int step) { // pilar cahaya, petir, dan kepakan naga
        Location base = p.getLocation().subtract(0, 5, 0);
        for (int k = 0; k < 6; k++) {
            double a = k * Math.PI / 3 + step * 0.2;
            for (double y = 0; y < 2 + step * 0.35; y += 0.6)
                dot(base.clone().add(Math.cos(a) * 4, y, Math.sin(a) * 4), c, 1.8f);
        }
        if (step % 7 == 6) {
            double a = step;
            p.getWorld().strikeLightningEffect(base.clone().add(Math.cos(a) * 6, 0, Math.sin(a) * 6));
        }
        if (step % 4 == 0) p.playSound(p, Sound.ENTITY_ENDER_DRAGON_FLAP, 0.7f, 0.6f + step * 0.03f);
        p.getWorld().spawnParticle(Particle.PORTAL, p.getLocation(), 30, 0.5, 0.8, 0.5, 1);
    }

    private void zoom(Player p, int amp) {
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, amp, false, false, false));
    }

    private void flash(Player p, String text, long delay) {
        later(delay, () -> p.showTitle(Title.title(Component.empty(), gradient(text, Color.fromRGB(150, 120, 220)))));
    }

    private void reveal(Player p, Soul so) {
        rolling.remove(p.getUniqueId());
        if (!p.isOnline()) return;
        land(p);
        p.removePotionEffect(PotionEffectType.DARKNESS);
        p.removePotionEffect(PotionEffectType.SLOWNESS);
        var tint = net.kyori.adventure.text.format.TextColor.color(so.color.asRGB());
        card(p, so, "✦ KAMU ADALAH JIWA " + so.title.toUpperCase(Locale.ROOT) + " ✦", 200, 4000, 800);
        p.playSound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1, 1);
        p.playSound(p, Sound.ITEM_TOTEM_USE, 0.5f, 1.2f);
        magicCircle(p.getLocation(), so.color);
        helix(p, so.color);
        for (int i = 1; i <= 5; i++) {
            int n = i;
            later(i * 3L, () -> ring(p.getLocation(), so.color, n));
        }
        p.getWorld().spawnParticle(Particle.END_ROD, p.getLocation().add(0, 1, 0), 80, 0.3, 0.6, 0.3, 0.15);
        refresh(p);
        String[] words = words(so);
        later(50, () -> {
            if (!p.isOnline()) return;
            card(p, so, words[0], 0, 3000, 1000);
        });
        for (int i = 0; i < words.length; i++) {
            String line = words[i];
            later(30 + i * 30L, () -> {
                p.sendMessage(Component.text("✦ " + line, tint));
                p.playSound(p, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.8f, 1);
            });
        }
        later(40 + words.length * 30L, () -> { if (p.isOnline()) explain(p, so); });
        if (so == Soul.DETERMINATION)
            Bukkit.broadcast(Component.text(p.getName() + " mendapatkan DETERMINATION!", NamedTextColor.RED));
    }

    private String[] traits(Soul so) {
        return switch (so) {
            case DETERMINATION -> new String[]{"Tak pernah menyerah...", "Bangkit lagi...", "Tekadmu membara..."};
            case BRAVERY -> new String[]{"Tak gentar...", "Maju paling depan...", "Keberanianmu menyala..."};
            case JUSTICE -> new String[]{"Membela yang benar...", "Tatapanmu tajam...", "Keadilan memanggilmu..."};
            case KINDNESS -> new String[]{"Hatimu hangat...", "Suka melindungi...", "Kebaikanmu bersinar..."};
            case PATIENCE -> new String[]{"Tenang...", "Menunggu saat yang tepat...", "Kesabaranmu membeku tajam..."};
            case INTEGRITY -> new String[]{"Jujur pada dirimu...", "Tak goyah...", "Pendirianmu teguh..."};
            case HOPE -> new String[]{"Cahaya kecil...", "Tak pernah padam...", "Harapanmu bersinar..."};
            case EMPATHY -> new String[]{"Kamu merasakannya...", "Luka mereka, lukamu juga...", "Empatimu menghubungkan hati..."};
            case MONSTER -> new String[]{"...", "...", "..."};
            case SACRIFICE -> new String[]{"Ada harga yang harus dibayar...", "Dan kamu siap membayarnya...", "Pengorbananmu diingat..."};
            case PERSEVERANCE -> new String[]{"Terus melangkah...", "Tak kenal lelah...", "Kegigihanmu mengikat..."};
        };
    }

    private String[] words(Soul so) {
        return switch (so) {
            case DETERMINATION -> new String[]{"Kamu memiliki jiwa yang pantang menyerah.", "Saat yang lain tumbang, kamu memilih berdiri lagi."};
            case BRAVERY -> new String[]{"Kamu memiliki jiwa yang berani.", "Takut boleh datang, tapi kakimu tetap melangkah maju."};
            case JUSTICE -> new String[]{"Kamu memiliki jiwa yang adil.", "Tak ada kejahatan yang luput dari pandanganmu."};
            case KINDNESS -> new String[]{"Kamu memiliki jiwa yang baik hati.", "Tanganmu diciptakan untuk menjaga, bukan hanya melawan."};
            case PATIENCE -> new String[]{"Kamu memiliki jiwa yang sabar.", "Kamu tahu, serangan terbaik datang di saat yang tepat."};
            case INTEGRITY -> new String[]{"Kamu memiliki jiwa yang teguh.", "Setinggi apa pun kamu melompat, kamu tetap jadi dirimu."};
            case HOPE -> new String[]{"Kamu memiliki jiwa yang penuh harapan.", "Saat semua gelap, kamulah cahayanya."};
            case EMPATHY -> new String[]{"Kamu memiliki jiwa yang penuh empati.", "Kamu tidak pernah membiarkan orang lain terluka sendirian."};
            case MONSTER -> new String[]{"Kamu memiliki jiwa monster.", "Hatimu terbalik, tapi kekuatanmu nyata."};
            case SACRIFICE -> new String[]{"Kamu memiliki jiwa yang rela berkorban.", "Demi mereka, kamu berani kehilangan dirimu."};
            case PERSEVERANCE -> new String[]{"Kamu memiliki jiwa yang gigih.", "Selangkah demi selangkah, tak ada yang bisa lolos darimu."};
        };
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.LOW)
    public void safeWhileRolling(EntityDamageEvent e) { // gacha gelap, jadi pemain dilindungi
        if (rolling.contains(e.getEntity().getUniqueId()) || cinema.contains(e.getEntity().getUniqueId())
                || choosing.getOrDefault(e.getEntity().getUniqueId(), 0L) > System.currentTimeMillis()) e.setCancelled(true);
    }

    private boolean openingCountdown;

    private final Set<UUID> cinema = new HashSet<>();

    // Pembukaan: kamera berkeliling ke tiap peserta selama hitung mundur, lalu semua roll bersamaan
    private void rollAll(CommandSender admin) {
        if (openingCountdown) { admin.sendMessage("Ritual sedang berjalan."); return; }
        List<Player> list = new ArrayList<>(Bukkit.getOnlinePlayers());
        list.removeIf(o -> soul(o) != null || downed.containsKey(o.getUniqueId()) || o.isDead() || rolling.contains(o.getUniqueId()));
        if (list.isEmpty()) { admin.sendMessage("Tidak ada pemain tanpa jiwa."); return; }
        openingCountdown = true;
        int n = list.size();
        int total = Math.max(300, Math.min(1200, n * 40)); // 15 detik, 2 detik per pemain, maks 60 detik
        int per = Math.max(1, total / n);
        for (Player o : list) {
            o.leaveVehicle();
            o.closeInventory();
            set(o, "cine.mode", o.getGameMode().name());
            set(o, "cine.loc", o.getLocation());
            cinema.add(o.getUniqueId());
            o.playSound(o, Sound.BLOCK_END_PORTAL_SPAWN, 0.6f, 0.6f);
        }
        save();
        admin.sendMessage("Ritual untuk " + n + " pemain, hitung mundur " + total / 20 + " detik.");
        cinemaTick(admin, list, per, total, 0, -1, null);
    }

    private void cinemaTick(CommandSender admin, List<Player> list, int per, int total, int tick, int shown, ItemDisplay cam) {
        list.removeIf(o -> !o.isOnline() || !cinema.contains(o.getUniqueId()));
        if (list.isEmpty() || tick >= total) {
            if (cam != null) cam.remove();
            for (Player o : list) restoreCinema(o);
            openingCountdown = false;
            later(10, () -> list.forEach(o -> { if (o.isOnline() && soul(o) == null) roll(o); }));
            return;
        }
        int index = Math.min(list.size() - 1, tick / per);
        Player star = list.get(index);
        Location home = data.getLocation(path(star, "cine.loc"));
        if (home == null) home = star.getLocation();
        if (index != shown || cam == null || !cam.isValid()) { // ganti bintang kamera
            if (cam != null) cam.remove();
            backToBody(star);
            cam = home.getWorld().spawn(home.clone().add(0, 3, 4), ItemDisplay.class, x -> {
                x.setPersistent(false);
                x.setTeleportDuration(2);
            });
            magicCircle(home, Color.fromRGB(170, 90, 255));
            home.getWorld().strikeLightningEffect(home);
        }
        double a = tick * 0.05;
        Location view = home.clone().add(Math.cos(a) * 4.5, 2.6 + Math.sin(tick * 0.03), Math.sin(a) * 4.5);
        view.setDirection(home.clone().add(0, 1.2, 0).toVector().subtract(view.toVector()));
        cam.teleport(view);
        for (Player o : list) {
            if (o == star) continue;
            if (o.getGameMode() != GameMode.SPECTATOR) o.setGameMode(GameMode.SPECTATOR);
            if (o.getSpectatorTarget() != cam) {
                o.teleport(view);
                o.setSpectatorTarget(cam);
            }
        }
        if (tick % 4 == 0) { // pusaran di sekitar bintang
            for (int k = 0; k < 3; k++) {
                double b = tick * 0.2 + k * Math.PI * 2 / 3;
                dot(home.clone().add(Math.cos(b) * 1.5, (tick % 40) / 15.0, Math.sin(b) * 1.5),
                        ROLLABLE[(tick / 8 + k) % ROLLABLE.length].color, 2f);
            }
        }
        if (tick % 20 == 0) {
            int left = (total - tick) / 20;
            Color c = ROLLABLE[(tick / 20) % ROLLABLE.length].color;
            for (Player o : list) {
                o.showTitle(Title.title(gradient("✦ " + left + " ✦", c), gradient("Jiwa " + star.getName() + " sedang dipanggil...", c),
                        Title.Times.times(java.time.Duration.ZERO, java.time.Duration.ofMillis(1100), java.time.Duration.ZERO)));
                o.playSound(o, Sound.ENTITY_WARDEN_HEARTBEAT, 1.5f, left <= 5 ? 1.4f : 1f);
                o.playSound(o, Sound.BLOCK_BELL_RESONATE, 0.6f, 0.6f + (total - tick) * 0.0005f);
            }
        }
        ItemDisplay current = cam;
        later(1, () -> cinemaTick(admin, list, per, total, tick + 1, index, current));
    }

    private void backToBody(Player p) { // kembali ke badan sendiri di tempat semula
        Location home = data.getLocation(path(p, "cine.loc"));
        String mode = data.getString(path(p, "cine.mode"));
        if (home == null || mode == null) return;
        if (p.getGameMode() == GameMode.SPECTATOR) p.setSpectatorTarget(null);
        p.teleport(home);
        p.setGameMode(GameMode.valueOf(mode));
        p.setFallDistance(0);
    }

    private void restoreCinema(Player p) {
        backToBody(p);
        set(p, "cine", null);
        cinema.remove(p.getUniqueId());
        save();
    }

    @EventHandler public void cinemaQuit(PlayerQuitEvent e) {
        if (cinema.contains(e.getPlayer().getUniqueId())) restoreCinema(e.getPlayer());
    }

    @EventHandler public void cinemaJoin(PlayerJoinEvent e) { // jaga-jaga kalau server mati di tengah ritual
        if (data.contains(path(e.getPlayer(), "cine"))) restoreCinema(e.getPlayer());
    }

    // Hati raksasa yang berputar di atas pemain selama roll
    private final Map<UUID, ItemDisplay> orbs = new HashMap<>();

    private ItemStack orbItem(Soul so) {
        ItemStack it = new ItemStack(Material.PAPER);
        ItemMeta m = it.getItemMeta();
        m.setItemModel(new NamespacedKey("tridente", "orb_" + so.name().toLowerCase(Locale.ROOT)));
        legacy(m, "orb_" + so.name().toLowerCase(Locale.ROOT));
        it.setItemMeta(m);
        return it;
    }

    private void orbSize(ItemDisplay d, float size, int ticks) {
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(ticks);
        var t = d.getTransformation();
        d.setTransformation(new org.bukkit.util.Transformation(t.getTranslation(), t.getLeftRotation(),
                new org.joml.Vector3f(size, size, size), t.getRightRotation()));
    }

    private void spawnOrb(Player p) {
        ItemDisplay d = p.getWorld().spawn(p.getLocation().add(0, 3.2, 0), ItemDisplay.class, x -> {
            x.setItemStack(orbItem(Soul.DETERMINATION));
            x.setPersistent(false);
            x.setBillboard(Display.Billboard.VERTICAL);
            x.setBrightness(new Display.Brightness(15, 15));
            x.setTeleportDuration(2);
        });
        orbSize(d, 1.6f, 10);
        orbs.put(p.getUniqueId(), d);
        followOrb(p, d, 0);
    }

    private void followOrb(Player p, ItemDisplay d, int tick) {
        if (!d.isValid()) return;
        if (!p.isOnline() || tick > 500) { d.remove(); orbs.remove(p.getUniqueId()); return; }
        Location at = p.getLocation().add(0, 3.2 + Math.sin(tick / 5.0) * 0.15, 0);
        at.setYaw(0);
        at.setPitch(0);
        d.teleport(at);
        later(2, () -> followOrb(p, d, tick + 2));
    }

    private void finale(Player p, Soul so) { // ledakan cahaya saat jiwa muncul
        ItemDisplay d = orbs.remove(p.getUniqueId());
        if (d != null && d.isValid()) {
            d.setItemStack(orbItem(so));
            orbSize(d, 4.5f, 8);
            later(60, () -> orbSize(d, 0f, 15));
            later(76, d::remove);
        }
        World w = p.getWorld();
        for (int step = 1; step <= 6; step++) {
            int n = step;
            later(step * 2L, () -> {
                Location c = p.getLocation().add(0, 1, 0);
                for (int i = 0; i < 70; i++) { // bola cahaya yang membesar
                    double y = 1 - 2.0 * (i + 0.5) / 70, rad = Math.sqrt(1 - y * y), a = i * 2.39996;
                    dot(c.clone().add(Math.cos(a) * rad * n, y * n, Math.sin(a) * rad * n), so.color, 2f);
                }
            });
        }
        w.spawnParticle(Particle.TOTEM_OF_UNDYING, p.getLocation().add(0, 1, 0), 150, 0.6, 1, 0.6, 0.6);
        w.spawnParticle(Particle.SOUL_FIRE_FLAME, p.getLocation().add(0, 1, 0), 80, 0.3, 0.5, 0.3, 0.25);
        for (double y = 0; y < 14; y += 0.35) { // pilar cahaya
            dot(p.getLocation().add(0, y, 0), so.color, 2.5f);
            if (((int) (y * 3)) % 3 == 0) w.spawnParticle(Particle.END_ROD, p.getLocation().add(0, y, 0), 2, 0.2, 0.1, 0.2, 0.02);
        }
        sfx(p, 0, Sound.BLOCK_END_PORTAL_SPAWN, 0.6f, 1.2f);
        sfx(p, 2, Sound.ITEM_TRIDENT_THUNDER, 0.8f, 0.8f);
        sfx(p, 4, Sound.BLOCK_BELL_RESONATE, 1f, 1f);
        sfx(p, 8, Sound.BLOCK_CONDUIT_ACTIVATE, 1f, 1.2f);
        for (int i = 0; i < 4; i++) sfx(p, 12 + i * 4L, Sound.BLOCK_NOTE_BLOCK_BELL, 1f, new float[]{0.8f, 1f, 1.2f, 1.6f}[i]);
    }

    private void rewind(Player p) {
        if (soul(p) != Soul.DETERMINATION || !active(p)) { msg(p, "Hanya untuk Determination yang aktif."); return; }
        if (left(p, "save2") > 0) { msg(p, "SAVE siap dalam " + left(p, "save2") + " detik."); return; }
        cooldown(p, "save2", reduced(p, 120)); save();
        Location at = p.getLocation(); double hp = p.getHealth();
        msg(p, "SAVE! Kembali dalam 10 detik.");
        sfx(p, 0, Sound.BLOCK_BEACON_ACTIVATE, 1f, 1.5f);
        for (int i = 7; i < 10; i++) sfx(p, i * 20L, Sound.BLOCK_NOTE_BLOCK_BELL, 1f, 0.8f + (i - 7) * 0.3f);
        saveMarker(p, at.clone());
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline() || p.isDead() || downed.containsKey(p.getUniqueId())) return;
            p.teleport(at);
            p.setHealth(Math.min(hp, p.getAttribute(Attribute.MAX_HEALTH).getValue()));
            burst(p, Soul.DETERMINATION);
            soulSfx(p, Soul.DETERMINATION);
            sfx(p, 0, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 0.7f);
        }, 200);
    }

    // Tanda di titik SAVE: hati melayang, hitung mundur, dan lingkaran merah
    private void saveMarker(Player p, Location at) {
        TextDisplay mark = at.getWorld().spawn(at.clone().add(0, 1.6, 0), TextDisplay.class, x -> {
            x.setPersistent(false);
            x.setBillboard(Display.Billboard.CENTER);
            x.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            x.setBrightness(new Display.Brightness(15, 15));
        });
        for (int t = 0; t < 200; t += 4) {
            int tick = t;
            later(t, () -> {
                if (!mark.isValid()) return;
                mark.text(Component.text()
                        .append(Component.text(String.valueOf(Soul.DETERMINATION.glyph), NamedTextColor.WHITE).font(Key.key("tridente", "souls")))
                        .append(Component.newline())
                        .append(Component.text("SAVE " + p.getName() + " " + (200 - tick + 19) / 20, NamedTextColor.RED))
                        .build());
                ring(at, Color.RED, 1.2);
                for (int k = 0; k < 2; k++) {
                    double a = tick * 0.12 + k * Math.PI;
                    dot(at.clone().add(Math.cos(a), (tick % 40) / 20.0, Math.sin(a)), Color.RED, 1.3f);
                }
            });
        }
        later(200, mark::remove);
    }

    // ---------- senjata Monster: Asgore dan Undyne ----------
    private final Map<UUID, Long> stunned = new HashMap<>();

    private Color tint(String id, Soul so) {
        return id.equals("asgore_trident") ? Color.fromRGB(230, 20, 20)
                : id.equals("undyne_spear") ? Color.fromRGB(40, 230, 255) : so.color;
    }

    private String monsterSkill(String id, int which) {
        if (id.equals("asgore_trident"))
            return which == 1 ? "King's Judgment" : which == 2 ? "Royal Flames" : which == 3 ? "Blue & Orange" : "Seven Souls";
        return which == 1 ? "Spear Rain" : which == 2 ? "Green Soul" : which == 3 ? "Ground Spears" : "The Undying";
    }

    private void monsterHold(Player p, String id) {
        if (id.equals("asgore_trident")) {
            buff(p, PotionEffectType.STRENGTH, 1);
            buff(p, PotionEffectType.RESISTANCE, 0);
            buff(p, PotionEffectType.FIRE_RESISTANCE, 0);
        } else {
            buff(p, PotionEffectType.SPEED, 1);
            buff(p, PotionEffectType.STRENGTH, 0);
            if (p.getHealth() <= 8) buff(p, PotionEffectType.RESISTANCE, 1); // Undying
        }
    }

    private boolean enemy(Player p, LivingEntity le) {
        if (le == p || le.isDead()) return false;
        if (le instanceof Player && !le.getWorld().getPVP()) return false;
        if (le instanceof Player o) return !friend(p, o) && !downed.containsKey(o.getUniqueId())
                && o.getGameMode() != GameMode.CREATIVE && o.getGameMode() != GameMode.SPECTATOR;
        return le instanceof Enemy; // villager, hewan, pet, dan armor stand aman
    }

    private boolean hitOk;

    @EventHandler(priority = EventPriority.MONITOR)
    public void skillResult(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player d && slashing.contains(d.getUniqueId())) hitOk = !e.isCancelled();
    }

    private final Map<UUID, Long> parryWindow = new HashMap<>();

    // Kris Shield diangkat: semua skill senjata Monster ditangkis selama 3 detik, lalu jeda 5 detik
    private boolean parry(Player o) {
        if (!o.isBlocking() || !"kris_shield".equals(id(o.getActiveItem()))) return false;
        long now = System.currentTimeMillis();
        if (now >= parryWindow.getOrDefault(o.getUniqueId(), 0L)) {
            if (left(o, "parry") > 0) return false;
            parryWindow.put(o.getUniqueId(), now + 3000);
            cooldown(o, "parry", 8); // 3 detik menangkis + 5 detik jeda
            msg(o, "Kris Shield menangkis! Jeda 5 detik.");
        }
        ring(o.getLocation(), Color.fromRGB(235, 70, 170), 1.6);
        o.getWorld().playSound(o.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1f, 1.4f);
        return true;
    }

    // false = serangan ditolak (safe zone, PvP mati, kebal), jadi efek lain juga dibatalkan
    private boolean hurt(Player p, LivingEntity le, double damage) {
        hitOk = false;
        if (le instanceof Player o && parry(o)) return false;
        le.setNoDamageTicks(0);
        slashing.add(p.getUniqueId());
        try { le.damage(damage * power(p), p); }
        finally { slashing.remove(p.getUniqueId()); }
        if (hitOk) monsterImpact(le, "asgore_trident".equals(id(p.getInventory().getItemInMainHand())));
        return hitOk;
    }

    // ledakan efek saat skill Monster dipakai
    private void monsterBurst(Player p, boolean asgore, boolean ultimate) {
        Color main = asgore ? Color.fromRGB(230, 20, 20) : Color.fromRGB(40, 230, 255);
        Color accent = asgore ? Color.fromRGB(255, 180, 30) : Color.WHITE;
        Particle fire = asgore ? Particle.FLAME : Particle.SOUL_FIRE_FLAME;
        Location base = p.getLocation();
        World w = base.getWorld();
        magicCircle(base, main);
        for (int i = 0; i < 40; i++) { // cincin api yang menyebar
            double a = i * Math.PI / 20;
            w.spawnParticle(fire, base.clone().add(0, 0.2, 0), 0, Math.cos(a), 0.02, Math.sin(a), 0.45);
        }
        int height = ultimate ? 24 : 12;
        for (int i = 0; i < height; i++) { // pilar cahaya berpilin
            final int n = i;
            later(i / 3, () -> {
                for (int k = 0; k < 3; k++) {
                    double a = n * 0.5 + k * Math.PI * 2 / 3, r = 1.8 - n * 0.05;
                    dot(base.clone().add(Math.cos(a) * r, n * 0.3, Math.sin(a) * r), k == 0 ? accent : main, 1.8f);
                }
                w.spawnParticle(fire, base.clone().add(0, n * 0.3, 0), 3, 0.15, 0.1, 0.15, 0.02);
            });
        }
        if (ultimate) {
            w.strikeLightningEffect(base);
            w.spawnParticle(Particle.EXPLOSION_EMITTER, base.clone().add(0, 1, 0), 1);
            for (int i = 1; i <= 5; i++) { double r = i * 2.5; Color tone = i % 2 == 0 ? main : accent; later(i * 3L, () -> ring(base, tone, r)); }
        }
    }

    // percikan pada musuh yang terkena skill Monster
    private void monsterImpact(LivingEntity le, boolean asgore) {
        Location at = le.getLocation().add(0, 1, 0);
        World w = at.getWorld();
        Color c = asgore ? Color.fromRGB(230, 20, 20) : Color.fromRGB(40, 230, 255);
        w.spawnParticle(Particle.SWEEP_ATTACK, at, 2, 0.3, 0.3, 0.3);
        w.spawnParticle(asgore ? Particle.LAVA : Particle.ELECTRIC_SPARK, at, asgore ? 8 : 25, 0.3, 0.4, 0.3, 0.2);
        for (double k = -1; k <= 1; k += 0.2) { // tanda silang
            dot(at.clone().add(k * 0.8, k * 0.8, 0), c, 1.3f);
            dot(at.clone().add(0, -k * 0.8, k * 0.8), Color.WHITE, 1f);
        }
    }

    // sayap cahaya di punggung selama Enhance
    private void monsterWings(Player p, Color c) {
        Vector look = p.getLocation().getDirection().setY(0).normalize();
        Vector side = new Vector(-look.getZ(), 0, look.getX());
        Location back = p.getLocation().add(0, 1.3, 0).subtract(look.multiply(0.4));
        for (int wing = -1; wing <= 1; wing += 2)
            for (int feather = 0; feather < 4; feather++)
                for (double k = 0.25; k <= 1; k += 0.15) {
                    double out = k * (1.7 - feather * 0.25);
                    double up = Math.sin(k * Math.PI * 0.7) * (0.9 - feather * 0.3) - feather * 0.15;
                    dot(back.clone().add(side.clone().multiply(wing * out)).add(0, up, 0), feather == 0 ? Color.WHITE : c, 0.8f);
                }
    }

    private void monsterCast(Player p, String id, int which) {
        if (!matches(p, id) || downed.containsKey(p.getUniqueId()) || stunned.containsKey(p.getUniqueId())) return;
        String key = which == 1 ? "blade" : which == 2 ? "second" : which == 3 ? "third" : "ult";
        if (left(p, key) > 0) { msg(p, monsterSkill(id, which) + " siap dalam " + left(p, key) + " detik"); return; }
        boolean asgore = id.equals("asgore_trident");
        LivingEntity target = null;
        if (!asgore && which == 2) {
            if (p.getTargetEntity(24) instanceof LivingEntity le && enemy(p, le)) target = le;
            else { msg(p, "Bidik seorang musuh dulu"); return; }
        }
        int[] cd = asgore ? new int[]{30, 25, 20, 90} : new int[]{14, 22, 16, 90};
        cooldown(p, key, reduced(p, cd[which - 1]));
        flourish(p, Soul.MONSTER, monsterSkill(id, which));
        monsterBurst(p, asgore, which == 4);
        switch (which) {
            case 1 -> { if (asgore) judgment(p); else spearRain(p); }
            case 2 -> { if (asgore) flames(p); else greenSoul(p, target); }
            case 3 -> { if (asgore) blueOrange(p); else groundSpears(p); }
            default -> { if (asgore) sevenSouls(p); else undying(p); }
        }
    }

    // semua musuh di sekitar tunduk: tidak bisa jalan, memukul, atau memakai skill
    private void judgment(Player p) {
        Color red = tint("asgore_trident", Soul.MONSTER);
        for (float roll : new float[]{0, 180}) slash(p, "asgore", Soul.MONSTER, 0, 1.0, roll, 12f, 0, 12);
        for (int i = 1; i <= 4; i++) { double r = i * 3; later(i * 2L, () -> ring(p.getLocation(), red, r)); }
        sfx(p, 0, Sound.ENTITY_WARDEN_ROAR, 1f, 0.7f);
        sfx(p, 4, Sound.ITEM_MACE_SMASH_GROUND_HEAVY, 1f, 0.6f);
        monsterBreak(p, inFront(p, 3), 2);
        for (LivingEntity le : p.getLocation().getNearbyLivingEntities(12)) {
            if (!enemy(p, le)) continue;
            if (!hurt(p, le, 14)) continue;
            if (le instanceof Player o) {
                stun(o, 3);
                o.showTitle(Title.title(Component.empty(), gradient("TUNDUKLAH", red)));
            } else debuff(le, PotionEffectType.SLOWNESS, 3, 9);
        }
    }

    private void stun(Player o, int seconds) {
        long until = System.currentTimeMillis() + seconds * 1000L;
        stunned.put(o.getUniqueId(), until);
        o.leaveVehicle();
        o.setPose(Pose.SNEAKING, true);
        later(seconds * 20L, () -> { if (stunned.remove(o.getUniqueId(), until)) unstun(o); });
    }

    private void unstun(Player o) {
        if (!downed.containsKey(o.getUniqueId())) o.setPose(Pose.STANDING, false);
    }

    // tiga gelombang api yang melebar, sambil menyapu trisula
    private void flames(Player p) {
        Location center = p.getLocation();
        Set<UUID> hit = new HashSet<>();
        monsterBreak(p, inFront(p, 4), 2);
        for (int wave = 1; wave <= 3; wave++) {
            double r = wave * 4;
            float roll = wave == 2 ? -215 : 35;
            later((wave - 1) * 8L, () -> {
                if (!p.isOnline() || p.isDead() || downed.containsKey(p.getUniqueId())) return;
                slash(p, "asgore", Soul.MONSTER, 0.5, 1.2, roll, (float) r, 0, 9);
                for (int i = 0; i < 48; i++) {
                    double a = i * Math.PI / 24;
                    center.getWorld().spawnParticle(Particle.FLAME, center.clone().add(Math.cos(a) * r, 0.3, Math.sin(a) * r), 4, 0.1, 0.3, 0.1, 0.02);
                }
                center.getWorld().playSound(center, Sound.ENTITY_BLAZE_SHOOT, 1f, 0.6f);
                for (LivingEntity le : center.getNearbyLivingEntities(r)) {
                    if (!enemy(p, le) || !hit.add(le.getUniqueId())) continue;
                    if (!hurt(p, le, 14)) continue;
                    le.setFireTicks(120);
                    debuff(le, PotionEffectType.WEAKNESS, 6, 1);
                    debuff(le, PotionEffectType.WITHER, 5, 1);
                    if (le instanceof Player o) { // No Mercy: shield dimatikan
                        o.setCooldown(Material.SHIELD, 100);
                        o.clearActiveItem();
                    }
                }
            });
        }
    }

    private void spearRain(Player p) {
        List<LivingEntity> targets = new ArrayList<>();
        for (LivingEntity le : p.getLocation().getNearbyLivingEntities(20))
            if (enemy(p, le) && (le instanceof Player || le instanceof Monster) && p.hasLineOfSight(le)) targets.add(le);
        targets.sort(Comparator.comparingDouble(le -> le.getLocation().distanceSquared(p.getLocation())));
        if (targets.size() > 6) targets = targets.subList(0, 6);
        Location ahead = p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(7));
        for (int volley = 0; volley < 3; volley++) {
            final List<LivingEntity> list = targets;
            final boolean breaks = volley == 0; // hanya gelombang pertama yang merusak tanah
            later(volley * 12L, () -> {
                if (!p.isOnline() || p.isDead() || downed.containsKey(p.getUniqueId())) return;
                if (list.isEmpty()) fall(p, ahead.clone(), breaks);
                else for (LivingEntity le : list) if (le.isValid() && le.getWorld() == p.getWorld()) fall(p, le.getLocation(), breaks);
            });
        }
    }

    // satu tombak jatuh dari langit, ada lingkaran peringatan dulu
    private void fall(Player p, Location at, boolean breaks) {
        ring(at, Color.fromRGB(40, 230, 255), 1.8);
        at.getWorld().playSound(at, Sound.BLOCK_BEACON_POWER_SELECT, 0.6f, 2f);
        ItemDisplay d = spear(at.clone().add(0, 9, 0), new Vector(0, -1, 0));
        for (int t = 1; t <= 12; t++) later(t, () -> { if (d.isValid() && d.getLocation().getY() > at.getY() + 1) d.teleport(d.getLocation().add(0, -0.8, 0)); });
        later(13, () -> {
            d.remove();
            at.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, at.clone().add(0, 0.5, 0), 40, 0.6, 0.4, 0.6, 0.3);
            at.getWorld().playSound(at, Sound.ITEM_TRIDENT_HIT_GROUND, 1f, 0.8f);
            if (!p.isOnline()) return;
            if (breaks && at.getWorld() == p.getWorld()) monsterBreak(p, at, 1);
            for (LivingEntity le : at.getNearbyLivingEntities(2.5))
                if (enemy(p, le) && hurt(p, le, 9)) { debuff(le, PotionEffectType.GLOWING, 4, 0); le.setNoDamageTicks(0); }
        });
    }

    private ItemDisplay spear(Location at, Vector direction) {
        ItemStack it = item("undyne_spear", Material.PAPER, "Spear");
        at.setDirection(new Vector(0, 0, 1));
        return at.getWorld().spawn(at, ItemDisplay.class, x -> {
            x.setItemStack(it);
            x.setPersistent(false);
            x.setTeleportDuration(1);
            x.setBrightness(new Display.Brightness(15, 15));
            x.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            x.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(),
                    new org.joml.Quaternionf().rotationTo(new org.joml.Vector3f(0, 1, 0),
                            new org.joml.Vector3f((float) direction.getX(), (float) direction.getY(), (float) direction.getZ()).normalize()),
                    new org.joml.Vector3f(1.1f, 1.1f, 1.1f), new org.joml.Quaternionf()));
        });
    }

    // jiwa hijau ala Undyne: musuh terkunci, lalu ditusuk dari empat arah
    private void greenSoul(Player p, LivingEntity target) {
        if (!hurt(p, target, 1)) return; // dilindungi: jangan dikunci
        Color green = Color.fromRGB(40, 220, 90);
        if (target instanceof Player o) {
            stun(o, 3);
            o.showTitle(Title.title(Component.empty(), gradient("JIWAMU HIJAU", green)));
        } else debuff(target, PotionEffectType.SLOWNESS, 3, 9);
        for (int t = 0; t < 60; t += 5) later(t, () -> { if (target.isValid()) ring(target.getLocation(), green, 1.4); });
        Vector[] from = {new Vector(1, 0, 0), new Vector(-1, 0, 0), new Vector(0, 0, 1), new Vector(0, 0, -1)};
        var random = ThreadLocalRandom.current();
        for (int i = 0; i < 6; i++) {
            Vector side = from[random.nextInt(4)];
            boolean yellow = i == 2 || i == 5; // datang dari satu sisi, lalu pindah ke seberang
            later(8 + i * 9L, () -> {
                if (!p.isOnline() || p.isDead() || !target.isValid() || target.getWorld() != p.getWorld() || !enemy(p, target)) return;
                ItemDisplay d = spear(target.getLocation().add(side.clone().multiply(5)).add(0, 1, 0), side.clone().multiply(-1));
                Vector real = yellow ? side.clone().multiply(-1) : side;
                if (yellow) ring(target.getLocation().add(0, 1, 0), Color.YELLOW, 2.5);
                for (int t = 1; t <= 5; t++) {
                    int step = t;
                    later(t, () -> {
                        if (!d.isValid() || !target.isValid()) return;
                        if (yellow && step == 3) { d.remove(); return; }
                        d.teleport(d.getLocation().add(side.clone().multiply(-0.8)));
                    });
                }
                if (yellow) later(3, () -> {
                    if (!target.isValid()) return;
                    ItemDisplay back = spear(target.getLocation().add(real.clone().multiply(4)).add(0, 1, 0), real.clone().multiply(-1));
                    for (int t = 1; t <= 4; t++) later(t, () -> { if (back.isValid()) back.teleport(back.getLocation().add(real.clone().multiply(-0.8))); });
                    later(5, back::remove);
                });
                later(8, () -> {
                    d.remove();
                    if (!p.isOnline() || !target.isValid() || !enemy(p, target)) return;
                    // shield yang menghadap arah datangnya tombak menangkisnya
                    if (target instanceof Player o && o.isBlocking() && !"kris_shield".equals(id(o.getActiveItem()))
                            && o.getLocation().getDirection().setY(0).normalize().dot(real) > 0.7) {
                        o.getWorld().playSound(o.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1f, 1.6f);
                        return;
                    }
                    target.setNoDamageTicks(0);
                    hurt(p, target, 5);
                    target.getWorld().playSound(target.getLocation(), Sound.ITEM_TRIDENT_HIT, 1f, 1.2f);
                });
            });
        }
    }

    private boolean casting(Player p) { return p.isOnline() && !p.isDead() && !downed.containsKey(p.getUniqueId()); }

    // kotak merah peringatan, lalu tombak mencuat dari tanah berurutan ke depan
    private void groundSpears(Player p) {
        Location start = p.getLocation();
        Vector dir = start.getDirection().setY(0).normalize();
        Vector side = new Vector(-dir.getZ(), 0, dir.getX());
        Set<UUID> hit = new HashSet<>();
        for (int step = 1; step <= 7; step++) {
            Location row = start.clone().add(dir.clone().multiply(step * 2));
            later(step * 3L, () -> {
                if (!casting(p)) return;
                for (int k = -1; k <= 1; k++) {
                    final boolean middle = k == 0;
                    Location at = row.clone().add(side.clone().multiply(k * 1.6));
                    for (double a = -0.6; a <= 0.6; a += 0.3) {
                        dot(at.clone().add(a, 0.15, -0.6), Color.RED, 1f);
                        dot(at.clone().add(a, 0.15, 0.6), Color.RED, 1f);
                        dot(at.clone().add(-0.6, 0.15, a), Color.RED, 1f);
                        dot(at.clone().add(0.6, 0.15, a), Color.RED, 1f);
                    }
                    later(12, () -> {
                        if (!casting(p)) return;
                        ItemDisplay d = spear(at.clone().add(0, -1.5, 0), new Vector(0, 1, 0));
                        for (int t = 1; t <= 3; t++) later(t, () -> { if (d.isValid()) d.teleport(d.getLocation().add(0, 0.9, 0)); });
                        later(14, d::remove);
                        at.getWorld().playSound(at, Sound.ITEM_TRIDENT_HIT_GROUND, 0.6f, 1.4f);
                        if (middle && at.getWorld() == p.getWorld()) monsterBreak(p, at, 0);
                        for (LivingEntity le : at.getNearbyLivingEntities(1.4)) {
                            if (!enemy(p, le) || !hit.add(le.getUniqueId())) continue;
                            if (!hurt(p, le, 12)) continue;
                            le.setVelocity(new Vector(0, 0.8, 0));
                        }
                    });
                }
            });
        }
    }

    // mode Undying: buff 10 detik, lalu lingkaran tombak mengepung tiap musuh
    private void undying(Player p) {
        effect(p, PotionEffectType.SPEED, 10, 2);
        effect(p, PotionEffectType.STRENGTH, 10, 1);
        effect(p, PotionEffectType.ABSORPTION, 10, 2);
        p.showTitle(Title.title(Component.empty(), gradient("NGAHHH!", tint("undyne_spear", Soul.MONSTER))));
        sfx(p, 0, Sound.ENTITY_WARDEN_SONIC_CHARGE, 1f, 1.4f);
        List<LivingEntity> targets = new ArrayList<>();
        for (LivingEntity le : p.getLocation().getNearbyLivingEntities(14))
            if (targets.size() < 4 && enemy(p, le) && (le instanceof Player || le instanceof Monster) && p.hasLineOfSight(le)) targets.add(le);
        for (int wave = 0; wave < 3; wave++) later(15 + wave * 25L, () -> {
            if (!casting(p)) return;
            for (LivingEntity le : targets) {
                if (!le.isValid() || le.getWorld() != p.getWorld() || !enemy(p, le)) continue;
                Location mid = le.getLocation().add(0, 1, 0); // posisi dikunci, bisa dihindari
                List<ItemDisplay> ring = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    Vector out = new Vector(Math.cos(i * Math.PI / 4), 0, Math.sin(i * Math.PI / 4));
                    ring.add(spear(mid.clone().add(out.clone().multiply(4)), out.clone().multiply(-1)));
                }
                later(10, () -> {
                    for (int t = 0; t < 4; t++) later(t, () -> {
                        for (ItemDisplay d : ring) if (d.isValid())
                            d.teleport(d.getLocation().add(mid.toVector().subtract(d.getLocation().toVector()).multiply(0.4)));
                    });
                    later(5, () -> {
                        ring.forEach(ItemDisplay::remove);
                        if (!casting(p) || !le.isValid() || le.getWorld() != mid.getWorld() || !enemy(p, le)) return;
                        if (le.getLocation().add(0, 1, 0).distanceSquared(mid) > 4) return;
                        le.setNoDamageTicks(0);
                        hurt(p, le, 7);
                        mid.getWorld().playSound(mid, Sound.ITEM_TRIDENT_THUNDER, 0.6f, 1.6f);
                    });
                });
            }
        });
    }

    // biru: kena kalau bergerak. Oranye: kena kalau diam.
    private void blueOrange(Player p) {
        Location center = p.getLocation();
        boolean first = ThreadLocalRandom.current().nextBoolean();
        for (int wave = 0; wave < 2; wave++) {
            boolean blue = first == (wave == 0);
            Color c = blue ? Color.fromRGB(30, 140, 255) : Color.fromRGB(255, 140, 0);
            later(wave * 30L, () -> {
                if (!casting(p)) return;
                ring(center, c, 9);
                Map<LivingEntity, Location> before = new HashMap<>();
                for (LivingEntity le : center.getNearbyLivingEntities(9)) {
                    if (!enemy(p, le)) continue;
                    before.put(le, le.getLocation());
                    if (le instanceof Player o) o.showTitle(Title.title(Component.empty(),
                            gradient(blue ? "BIRU: DIAM!" : "ORANYE: BERGERAK!", c),
                            Title.Times.times(java.time.Duration.ZERO, java.time.Duration.ofMillis(900), java.time.Duration.ofMillis(200))));
                }
                later(20, () -> { // posisi acuan diambil setelah pemain sempat bereaksi
                    for (LivingEntity le : before.keySet()) before.put(le, le.getLocation());
                });
                later(26, () -> {
                    if (!casting(p)) return;
                    for (float roll : new float[]{0, 180}) slash(p, "asgore", Soul.MONSTER, 0, 1.0, roll, 9f, 0, 8);
                    before.forEach((le, old) -> {
                        if (!le.isValid() || le.getWorld() != old.getWorld() || !enemy(p, le)) return;
                        boolean moved = le.getLocation().distanceSquared(old) > 0.09;
                        if (moved != blue) return;
                        le.setNoDamageTicks(0);
                        if (hurt(p, le, 14)) le.setFireTicks(60);
                    });
                });
            });
        }
    }

    // tujuh jiwa mengitari raja, lalu melesat satu per satu ke musuh terdekat
    private void sevenSouls(Player p) {
        Soul[] seven = {Soul.DETERMINATION, Soul.BRAVERY, Soul.JUSTICE, Soul.KINDNESS, Soul.PATIENCE, Soul.INTEGRITY, Soul.PERSEVERANCE};
        sfx(p, 0, Sound.BLOCK_BEACON_ACTIVATE, 1f, 0.6f);
        for (int i = 0; i < 7; i++) {
            int n = i;
            Soul so = seven[i];
            ItemDisplay d = p.getWorld().spawn(p.getLocation().add(0, 2, 0), ItemDisplay.class, x -> {
                x.setItemStack(orbItem(so));
                x.setPersistent(false);
                x.setTeleportDuration(2);
                x.setBillboard(Display.Billboard.CENTER);
                x.setBrightness(new Display.Brightness(15, 15));
            });
            int launch = 40 + n * 6;
            for (int t = 1; t < launch; t++) {
                int tick = t;
                later(t, () -> {
                    if (!d.isValid()) return;
                    if (!casting(p) || d.getWorld() != p.getWorld()) { d.remove(); return; }
                    double a = tick * 0.2 + n * Math.PI * 2 / 7;
                    d.teleport(p.getLocation().add(Math.cos(a) * 3, 2.2, Math.sin(a) * 3));
                    dot(d.getLocation(), so.color, 1.2f);
                });
            }
            later(launch, () -> {
                if (!d.isValid()) return;
                Location from = d.getLocation();
                d.remove();
                if (!casting(p) || from.getWorld() != p.getWorld()) return;
                LivingEntity best = null;
                for (LivingEntity le : p.getLocation().getNearbyLivingEntities(20)) {
                    if (!enemy(p, le) || !(le instanceof Player || le instanceof Monster) || !p.hasLineOfSight(le)) continue;
                    if (best == null || le.getLocation().distanceSquared(from) < best.getLocation().distanceSquared(from)) best = le;
                }
                if (best == null) return;
                Vector line = best.getLocation().add(0, 1, 0).toVector().subtract(from.toVector());
                for (double k = 0; k <= 1; k += 0.05) dot(from.clone().add(line.clone().multiply(k)), so.color, 1.8f);
                best.setNoDamageTicks(0);
                hurt(p, best, 6);
                monsterBreak(p, best.getLocation(), 1);
                best.getWorld().playSound(best.getLocation(), Sound.BLOCK_AMETHYST_CLUSTER_BREAK, 1f, 0.7f + n * 0.1f);
            });
        }
    }

    // ---------- batasan saat tunduk ----------
    @EventHandler(ignoreCancelled = true)
    public void stunMove(PlayerMoveEvent e) {
        if (!stunned.containsKey(e.getPlayer().getUniqueId())) return;
        Location to = e.getTo().clone(), from = e.getFrom();
        to.setX(from.getX());
        to.setZ(from.getZ());
        to.setY(Math.min(from.getY(), to.getY())); // boleh jatuh, tidak boleh lompat
        e.setTo(to);
    }

    @EventHandler(ignoreCancelled = true)
    public void stunAttack(io.papermc.paper.event.player.PrePlayerAttackEntityEvent e) {
        if (stunned.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void stunPearl(PlayerTeleportEvent e) {
        var cause = e.getCause();
        if (stunned.containsKey(e.getPlayer().getUniqueId()) && cause == PlayerTeleportEvent.TeleportCause.ENDER_PEARL) e.setCancelled(true);
    }

    @EventHandler public void stunQuit(PlayerQuitEvent e) {
        if (stunned.remove(e.getPlayer().getUniqueId()) != null) unstun(e.getPlayer());
    }

    // ---------- upgrade: Kris Shield dan Hammer of Justice ----------
    private boolean isUpgrade(String id) { return "kris_shield".equals(id) || "justice_hammer".equals(id); }

    private ItemStack upgradeItem(String id, Material base, String name, Color c, String... info) {
        ItemStack it = item(id, base, name);
        ItemMeta m = it.getItemMeta();
        m.displayName(gradient("✦ " + name + " ✦", c));
        List<Component> lore = new ArrayList<>();
        for (String text : info) lore.add(line(text, NamedTextColor.GRAY));
        m.lore(lore);
        m.setUnbreakable(true);
        it.setItemMeta(m);
        return it;
    }

    private ItemStack krisShield() {
        return upgradeItem("kris_shield", Material.SHIELD, "Kris Shield", Color.fromRGB(235, 70, 170),
                "Dipegang (tangan mana pun): Resistance II,", "Regeneration, Fire Resistance, Absorption II.",
                "Saat menangkis: serangan dipantulkan 100%", "dan penyerang terpental.",
                "Menangkis semua skill senjata Monster", "(jeda 5 detik).");
    }

    private ItemStack justiceHammer() {
        return upgradeItem("justice_hammer", Material.MACE, "Hammer of Justice", Color.fromRGB(200, 200, 215),
                "Dipegang: Strength II, Speed II, tanpa fall damage.", "+8 damage, musuh melambat.",
                "Klik kanan: Justice Slam, hantam tanah", "radius 9 blok (jeda 10 detik).");
    }

    private void addUpgrades() {
        ShapedRecipe s = new ShapedRecipe(new NamespacedKey(this, "kris_shield"), krisShield());
        s.shape("NFN", "FSF", "NHN");
        s.setIngredient('N', Material.NETHERITE_INGOT);
        s.setIngredient('F', Material.PRISMARINE_CRYSTALS);
        s.setIngredient('S', Material.SHIELD);
        s.setIngredient('H', Material.NAUTILUS_SHELL);
        Bukkit.addRecipe(s);
        ShapedRecipe h = new ShapedRecipe(new NamespacedKey(this, "justice_hammer"), justiceHammer());
        h.shape("FSF", "NMN", "FHF");
        h.setIngredient('F', Material.PRISMARINE_CRYSTALS);
        h.setIngredient('S', Material.NETHER_STAR);
        h.setIngredient('N', Material.NETHERITE_INGOT);
        h.setIngredient('M', Material.MACE);
        h.setIngredient('H', Material.NAUTILUS_SHELL);
        Bukkit.addRecipe(h);
    }

    // enchant dari shield/mace lama ikut pindah; Soul Fragment dan Soul Heart harus asli
    private void upgrade(PrepareItemCraftEvent e, String result) {
        ItemStack out = result.equals("kris_shield") ? krisShield() : justiceHammer();
        for (ItemStack it : e.getInventory().getMatrix()) {
            if (it == null || it.getType().isAir()) continue;
            String own = id(it);
            Material t = it.getType();
            boolean ok = t == Material.PRISMARINE_CRYSTALS ? "soul_fragment".equals(own)
                    : t == Material.NAUTILUS_SHELL ? "soul_heart".equals(own)
                    : own == null; // Pure Soul dan item custom lain tidak ikut terpakai
            if (!ok) { e.getInventory().setResult(null); return; }
            if (t == Material.SHIELD || t == Material.MACE) out.addUnsafeEnchantments(it.getEnchantments());
        }
        e.getInventory().setResult(out);
    }

    private boolean holds(Player p, String what) {
        return what.equals(id(p.getInventory().getItemInMainHand())) || what.equals(id(p.getInventory().getItemInOffHand()));
    }

    // pemegang senjata Monster tidak bisa memakai shield apa pun, termasuk Kris Shield
    private boolean holdsMonster(Player p) { return holds(p, "asgore_trident") || holds(p, "undyne_spear"); }

    private void noShield() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!holdsMonster(p)) continue;
            if (p.getCooldown(Material.SHIELD) < 5) p.setCooldown(Material.SHIELD, 10);
            if (p.getActiveItem().getType() == Material.SHIELD) p.clearActiveItem();
        }
    }

    private void upgradeTick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (downed.containsKey(p.getUniqueId()) || p.getGameMode() == GameMode.SPECTATOR) continue;
            if (holds(p, "kris_shield") && !holdsMonster(p)) {
                buff(p, PotionEffectType.RESISTANCE, 1);
                buff(p, PotionEffectType.FIRE_RESISTANCE, 0);
                if (!p.hasPotionEffect(PotionEffectType.REGENERATION)) effect(p, PotionEffectType.REGENERATION, 5, 0);
                if (left(p, "krisguard") == 0) { // jeda supaya tidak bisa diisi ulang dengan ganti item
                    effect(p, PotionEffectType.ABSORPTION, 30, 1);
                    cooldown(p, "krisguard", 45);
                }
            }
            if ("justice_hammer".equals(id(p.getInventory().getItemInMainHand()))) {
                buff(p, PotionEffectType.STRENGTH, 1);
                buff(p, PotionEffectType.SPEED, 1);
                softFall.put(p.getUniqueId(), System.currentTimeMillis() + 2000);
                dot(p.getLocation().add(0, 0.2, 0), Color.fromRGB(255, 220, 90), 1.4f);
            }
        }
    }

    private boolean reflecting;

    @EventHandler(priority = EventPriority.MONITOR)
    public void shieldReflect(EntityDamageByEntityEvent e) {
        if (reflecting || !(e.getEntity() instanceof Player p) || !p.isBlocking()
                || !"kris_shield".equals(id(p.getActiveItem()))) return;
        Entity source = e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Entity s ? s : e.getDamager();
        if (!(source instanceof LivingEntity attacker) || attacker == p) return;
        if (attacker instanceof Player mate && friend(p, mate)) return; // serangan teman tidak dipantulkan
        double damage = e.getDamage();
        later(1, () -> {
            if (!p.isOnline() || attacker.isDead()) return;
            reflecting = true;
            slashing.add(p.getUniqueId());
            try { attacker.damage(damage, p); }
            finally { reflecting = false; slashing.remove(p.getUniqueId()); }
            Vector push = attacker.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
            if (push.lengthSquared() > 0) attacker.setVelocity(push.normalize().multiply(1.1).setY(0.4));
            ring(p.getLocation(), Color.fromRGB(235, 70, 170), 1.6);
            p.getWorld().playSound(p.getLocation(), Sound.BLOCK_ANVIL_LAND, 0.5f, 1.8f);
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void hammerHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || slashing.contains(p.getUniqueId())
                || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK || !(e.getEntity() instanceof LivingEntity t)
                || !"justice_hammer".equals(id(p.getInventory().getItemInMainHand()))) return;
        if (t instanceof Player mate && friend(p, mate)) return;
        e.setDamage(e.getDamage() + 8);
        debuff(t, PotionEffectType.SLOWNESS, 3, 1);
    }

    private void hammerSlam(Player p) {
        if (downed.containsKey(p.getUniqueId())) return;
        if (left(p, "hammer") > 0) { msg(p, "Justice Slam siap dalam " + left(p, "hammer") + " detik"); return; }
        cooldown(p, "hammer", 10);
        hop(p, new Vector(0, 0.9, 0));
        later(10, () -> { if (p.isOnline() && !p.isDead()) p.setVelocity(new Vector(0, -1.4, 0)); });
        later(16, () -> {
            if (!p.isOnline() || p.isDead() || downed.containsKey(p.getUniqueId())) return;
            Location at = p.getLocation();
            for (int i = 1; i <= 3; i++) { double r = i * 3; later(i * 2L, () -> ring(at, Color.fromRGB(255, 220, 90), r)); }
            at.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, at, 1);
            at.getWorld().strikeLightningEffect(at);
            at.getWorld().playSound(at, Sound.ITEM_MACE_SMASH_GROUND_HEAVY, 1.5f, 0.7f);
            for (LivingEntity le : at.getNearbyLivingEntities(9)) {
                if (!enemy(p, le)) continue;
                slashing.add(p.getUniqueId());
                hitOk = false;
                try { le.damage(18, p); }
                finally { slashing.remove(p.getUniqueId()); }
                if (!hitOk) continue;
                le.setVelocity(new Vector(0, 1.0, 0));
                debuff(le, PotionEffectType.SLOWNESS, 5, 2);
                debuff(le, PotionEffectType.WEAKNESS, 5, 1);
            }
        });
    }

    // ---------- Enhance: Shift 3x sambil memegang senjata monster ----------
    private final Map<UUID, org.bukkit.scheduler.BukkitTask> enhanced = new HashMap<>();
    private final Map<UUID, net.kyori.adventure.bossbar.BossBar> enhanceBar = new HashMap<>();
    private final Map<UUID, Deque<Long>> taps = new HashMap<>();

    private final Map<UUID, String> playing = new HashMap<>(); // pemakai -> potongan lagu yang sedang diputar

    @EventHandler
    public void enhanceTap(PlayerToggleSneakEvent e) {
        if (!e.isSneaking()) return;
        Player p = e.getPlayer();
        String w = id(p.getInventory().getItemInMainHand());
        if (w == null || !(w.equals("asgore_trident") || w.equals("undyne_spear"))
                || soul(p) != Soul.MONSTER) { taps.remove(p.getUniqueId()); return; }
        long now = System.currentTimeMillis();
        Deque<Long> q = taps.computeIfAbsent(p.getUniqueId(), k -> new ArrayDeque<>());
        q.addLast(now);
        while (now - q.peekFirst() > 1500) q.removeFirst();
        if (q.size() < 3) return;
        q.clear();
        startEnhance(p, w);
    }

    private void startEnhance(Player p, String w) {
        UUID u = p.getUniqueId();
        if (enhanced.containsKey(u) || !active(p) || downed.containsKey(u) || stunned.containsKey(u)) return;
        long wait = left(p, "enhance");
        if (wait > 0) { msg(p, "Enhance siap dalam " + (wait / 60) + " menit " + (wait % 60) + " detik"); return; }
        cooldown(p, "enhance", getConfig().getInt("enhance-jeda-detik", 3600));
        save();
        boolean asgore = w.equals("asgore_trident");
        Color c = tint(w, Soul.MONSTER);
        var bar = net.kyori.adventure.bossbar.BossBar.bossBar(gradient("✦ ENHANCE ✦", c), 1f,
                asgore ? net.kyori.adventure.bossbar.BossBar.Color.RED : net.kyori.adventure.bossbar.BossBar.Color.BLUE,
                net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS);
        enhanceBar.put(u, bar);
        p.showBossBar(bar);
        effect(p, PotionEffectType.ABSORPTION, 120, 2);
        flourish(p, Soul.MONSTER, "Enhance");
        Bukkit.broadcast(gradient(asgore ? "The King Of The Monster has AWAKEN." : "Battle Against A True HEROOO!!", c));
        magicCircle(p.getLocation(), c);
        int[] tick = {0};
        long start = System.currentTimeMillis();
        enhanced.put(u, Bukkit.getScheduler().runTaskTimer(this, () -> {
            int t = tick[0]++;
            if (t >= 2400 || !p.isOnline() || p.isDead() || downed.containsKey(u) || soul(p) != Soul.MONSTER) {
                endEnhance(p);
                return;
            }
            bar.progress(1f - t / 2400f);
            music(p, asgore, start); // lagu tetap main sampai Enhance selesai
            if (!w.equals(id(p.getInventory().getItemInMainHand()))) { // buff hanya saat dipegang
                return;
            }
            if (t % 10 == 0) {
                boost(p, PotionEffectType.STRENGTH, asgore ? 2 : 1);
                boost(p, PotionEffectType.SPEED, asgore ? 0 : 2);
                boost(p, PotionEffectType.RESISTANCE, 1);
                boost(p, PotionEffectType.REGENERATION, 1);
                if (asgore) boost(p, PotionEffectType.FIRE_RESISTANCE, 0);
                else boost(p, PotionEffectType.JUMP_BOOST, 1);
            }
            if (t % 8 == 0 && !p.isInvisible()) monsterWings(p, c);
            if (t % 3 == 0 && !p.isInvisible()) {
                for (int k = 0; k < 4; k++) {
                    double a = t * 0.15 + k * Math.PI / 2;
                    dot(p.getLocation().add(Math.cos(a) * 1.6, 0.2 + (t % 30) * 0.08, Math.sin(a) * 1.6), c, 1.5f);
                }
            }
        }, 1, 1));
    }

    private void boost(Player p, PotionEffectType type, int amp) {
        if (type.equals(PotionEffectType.REGENERATION)) { // jangan diulang terus, nanti tidak pernah memulihkan
            var now = p.getPotionEffect(type);
            if (now != null && now.getAmplifier() >= amp && now.getDuration() > 15) return;
            p.addPotionEffect(new PotionEffect(type, 100, amp, true, false, true));
            return;
        }
        p.addPotionEffect(new PotionEffect(type, 30, amp, true, false, true));
    }

    // Lagu dipotong per 4 detik: semua pendengar dapat potongan yang sama pada saat yang sama.
    // Yang baru mendekat ikut di potongan berikutnya. Keras-pelan diatur client sesuai jarak.
    private void music(Player p, boolean asgore, long start) {
        long part = (System.currentTimeMillis() - start) / 4000; // pakai jam asli, tidak ikut melambat saat lag
        if (part > 38) return;
        String key = "tridente:music." + (asgore ? "asgore." : "undyne.") + part;
        if (key.equals(playing.get(p.getUniqueId()))) return;
        playing.put(p.getUniqueId(), key);
        for (Player o : p.getWorld().getPlayers())
            if (o.getLocation().distanceSquared(p.getLocation()) <= 48 * 48)
                o.playSound(p, key, SoundCategory.RECORDS, 1f, 1f);
    }

    private void endEnhance(Player p) {
        UUID u = p.getUniqueId();
        var task = enhanced.remove(u);
        if (task == null) return;
        task.cancel();
        String key = playing.remove(u);
        if (key != null) for (Player o : Bukkit.getOnlinePlayers()) o.stopSound(key, SoundCategory.RECORDS);
        var bar = enhanceBar.remove(u);
        if (bar != null) p.hideBossBar(bar);
        if (p.isOnline()) msg(p, "Enhance berakhir.");
    }

    @EventHandler public void enhanceQuit(PlayerQuitEvent e) {
        endEnhance(e.getPlayer());
        taps.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler public void enhanceDeath(PlayerDeathEvent e) { endEnhance(e.getEntity()); }

    // ---------- skill (Shift + F) ----------
    @EventHandler(ignoreCancelled = true)
    public void swapCast(PlayerSwapHandItemsEvent e) { // skill jiwa: tangan utama kosong
        Player p = e.getPlayer();
        String hand = id(p.getInventory().getItemInMainHand());
        // F tanpa Shift sambil memegang senjata Monster: ultimate
        if (!p.isSneaking() && soul(p) == Soul.MONSTER && ("asgore_trident".equals(hand) || "undyne_spear".equals(hand))) {
            e.setCancelled(true);
            if (downed.containsKey(p.getUniqueId()) || stunned.containsKey(p.getUniqueId())) msg(p, "Kamu belum bisa memakai ultimate sekarang.");
            else if (!active(p)) msg(p, "Jiwamu retak.");
            else monsterCast(p, hand, 4);
            return;
        }
        if (p.isSneaking() && ("asgore_trident".equals(hand) || "undyne_spear".equals(hand))) e.setCancelled(true);
        if (!p.isSneaking() || soul(p) == null || downed.containsKey(p.getUniqueId())) return;
        if (stunned.containsKey(p.getUniqueId())) { e.setCancelled(true); return; }
        String held = id(p.getInventory().getItemInMainHand());
        if (soul(p) == Soul.MONSTER && held != null && isWeapon(held)) { // skill kedua senjata monster
            e.setCancelled(true);
            if (!active(p)) msg(p, "Jiwamu retak.");
            else monsterCast(p, held, 2);
            return;
        }
        if (!p.getInventory().getItemInMainHand().getType().isAir()) return; // pegang barang: F normal
        e.setCancelled(true);
        cast(p);
    }

    private boolean isSword(ItemStack it) { return it != null && it.getType().name().endsWith("_SWORD"); }

    private void cast(Player p) {
        if (!active(p)) { msg(p, "Jiwamu retak. Perbaiki dengan Soul Fragment."); return; }
        Soul so = soul(p);
        if (so == Soul.DETERMINATION) { msg(p, "Refuse aktif otomatis. Ultimate: /soul save"); return; }
        if (so == Soul.MONSTER) { msg(p, "Pegang Asgore's Trident atau Spear of Justice, lalu Shift + F."); return; }
        if (left(p, "skill") > 0) { msg(p, "Cooldown " + left(p, "skill") + " detik"); return; }
        boolean aw = awakened(p);
        Player target = p.getTargetEntity(30) instanceof Player t && !friend(p, t) ? t : null;
        if ((so == Soul.JUSTICE || so == Soul.PERSEVERANCE || (so == Soul.PATIENCE && !aw)) && target == null) {
            msg(p, "Bidik seorang musuh dulu"); return;
        }
        switch (so) {
            case BRAVERY -> {
                dash(p);
                slash(p, so, 1, 1.2, 45, 2.8f, 0.8, 7);
                if (aw) later(15, () -> slash(p, so, 1, 1.2, -45, 2.8f, 0.8, 7));
                if (aw) Bukkit.getScheduler().runTaskLater(this, () -> dash(p), 15);
            }
            case JUSTICE -> {
                effect(target, PotionEffectType.GLOWING, 10, 0);
                if (aw) effect(target, PotionEffectType.WEAKNESS, 10, 0);
            }
            case KINDNESS -> {
                double r = aw ? 12 : 6;
                List<Player> group = new ArrayList<>(p.getWorld().getNearbyPlayers(p.getLocation(), r));
                group.removeIf(o -> o != p && !friend(p, o));
                for (Player o : group) {
                    effect(o, PotionEffectType.ABSORPTION, 15, 1);
                    effect(o, PotionEffectType.REGENERATION, 5, 1);
                    burst(o, so);
                }
            }
            case PATIENCE -> {
                if (aw) {
                    for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), 8))
                        if (o != p && !friend(p, o)) effect(o, PotionEffectType.SLOWNESS, 3, 4);
                } else effect(target, PotionEffectType.SLOWNESS, 3, 4);
            }
            case INTEGRITY -> {
                p.setVelocity(p.getLocation().getDirection().multiply(0.6).setY(1.2));
                if (aw) Bukkit.getScheduler().runTaskLater(this, () -> shockwave(p, 0), 10);
            }
            case HOPE -> {
                for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), aw ? 12 : 6)) {
                    if (o != p && !friend(p, o)) continue;
                    for (PotionEffectType bad : List.of(PotionEffectType.POISON, PotionEffectType.WITHER, PotionEffectType.SLOWNESS,
                            PotionEffectType.WEAKNESS, PotionEffectType.DARKNESS, PotionEffectType.BLINDNESS))
                        if (!downed.containsKey(o.getUniqueId())) o.removePotionEffect(bad);
                    effect(o, PotionEffectType.REGENERATION, 6, 1);
                    burst(o, so);
                }
            }
            case EMPATHY -> {
                for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), aw ? 12 : 8)) {
                    if (o == p || friend(p, o)) continue;
                    effect(o, PotionEffectType.WEAKNESS, 6, 0);
                    effect(o, PotionEffectType.SLOWNESS, 6, 0);
                    if (aw) effect(o, PotionEffectType.GLOWING, 6, 0);
                    burst(o, so);
                }
            }
            case SACRIFICE -> {
                p.setHealth(Math.max(2, p.getHealth() - 6)); // korbankan sampai 3 hati
                effect(p, PotionEffectType.STRENGTH, 8, aw ? 1 : 0);
                for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), 8)) {
                    if (o == p || !friend(p, o) || o.isDead() || downed.containsKey(o.getUniqueId())) continue;
                    o.setHealth(Math.min(o.getAttribute(Attribute.MAX_HEALTH).getValue(), o.getHealth() + 8));
                    burst(o, so);
                }
            }
            case PERSEVERANCE -> web(target, aw ? 1 : 0);
            default -> { }
        }
        cooldown(p, "skill", reduced(p, so.cooldown));
        burst(p, so);
        soulSfx(p, so);
    }

    private void dash(Player p) {
        if (!p.isOnline() || p.isDead()) return;
        Vector v = p.getLocation().getDirection().multiply(1.6);
        v.setY(Math.min(v.getY(), 0.4) + 0.2);
        p.setVelocity(v);
        Set<UUID> hit = new HashSet<>();
        for (int i = 0; i < 8; i++)
            Bukkit.getScheduler().runTaskLater(this, () -> {
                for (Entity en : p.getNearbyEntities(1.5, 1.5, 1.5))
                    if (en instanceof LivingEntity le && !(en instanceof Player o && friend(p, o)) && hit.add(en.getUniqueId()))
                        le.damage(4 * power(p), p);
            }, i);
    }

    private void shockwave(Player p, int ticks) {
        if (!p.isOnline() || p.isDead() || ticks > 200) return;
        if (!p.isOnGround()) { Bukkit.getScheduler().runTaskLater(this, () -> shockwave(p, ticks + 2), 2); return; }
        for (Entity en : p.getNearbyEntities(4, 2, 4))
            if (en instanceof LivingEntity le && !(en instanceof Player o && friend(p, o))) {
                le.damage(4 * power(p), p);
                le.setVelocity(new Vector(0, 0.6, 0));
            }
        burst(p, Soul.INTEGRITY);
    }

    private void web(Player t, int radius) {
        List<Block> placed = new ArrayList<>();
        for (int x = -radius; x <= radius; x++)
            for (int z = -radius; z <= radius; z++) {
                Block b = t.getLocation().getBlock().getRelative(x, 0, z);
                if (b.getType() == Material.AIR) { b.setType(Material.COBWEB, false); webs.add(b); placed.add(b); }
            }
        Bukkit.getScheduler().runTaskLater(this, () -> placed.forEach(b -> {
            if (webs.remove(b) && b.getType() == Material.COBWEB) b.setType(Material.AIR, false);
        }), 100);
    }

    @EventHandler
    public void breakWeb(BlockBreakEvent e) { if (webs.contains(e.getBlock())) e.setDropItems(false); }

    @EventHandler
    public void flow(BlockFromToEvent e) { if (webs.contains(e.getToBlock())) e.setCancelled(true); }

    private void effect(Player p, PotionEffectType type, int seconds, int amp) {
        p.addPotionEffect(new PotionEffect(type, seconds * 20, amp));
    }

    private void burst(Player p, Soul so) {
        p.getWorld().spawnParticle(Particle.DUST, p.getLocation().add(0, 2.2, 0), 30, 0.4, 0.3, 0.4, 0,
                new Particle.DustOptions(so.color, 1.3f));
    }

    // ---------- pasif ----------
    private void passives() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!downed.containsKey(p.getUniqueId())) routeBuff(p); // tidak perlu punya jiwa
            if (!active(p)) continue;
            Soul so = soul(p);
            if (so == Soul.DETERMINATION && p.getHealth() <= 6 && !p.hasPotionEffect(PotionEffectType.REGENERATION))
                effect(p, PotionEffectType.REGENERATION, 5, 0);
            if (so == Soul.HOPE && p.getHealth() <= 8 && left(p, "hope") == 0) {
                effect(p, PotionEffectType.ABSORPTION, 10, 0);
                cooldown(p, "hope", 60);
            }
            if (so == Soul.EMPATHY && p.getWorld().getNearbyPlayers(p.getLocation(), 8).stream()
                    .anyMatch(o -> o != p && friend(p, o) && o.getHealth() <= 8))
                effect(p, PotionEffectType.RESISTANCE, 3, 0);
            if (so == Soul.SACRIFICE && p.getHealth() <= 6) effect(p, PotionEffectType.RESISTANCE, 3, 0);
            if (so == Soul.MONSTER) {
                effect(p, PotionEffectType.SPEED, 3, 0);
                int dread = num(p, "lv"), hope = num(p, "mercy");
                if (dread >= 3 && dread >= hope) effect(p, PotionEffectType.STRENGTH, 3, 0);
                else if (hope >= 3) effect(p, PotionEffectType.RESISTANCE, 3, 0);
            }
            if (so == Soul.BRAVERY && p.getHealth() <= 8) effect(p, PotionEffectType.STRENGTH, 3, 0);
            for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), 8)) {
                if (o == p || !active(o) || !friend(p, o)) continue;
                Soul other = soul(o);
                if (pair(so, other, Soul.BRAVERY, Soul.KINDNESS)) effect(p, PotionEffectType.REGENERATION, 3, 0);
                if (pair(so, other, Soul.JUSTICE, Soul.PATIENCE)) effect(p, PotionEffectType.SPEED, 3, 0);
                if (pair(so, other, Soul.INTEGRITY, Soul.PERSEVERANCE)) effect(p, PotionEffectType.RESISTANCE, 3, 0);
            }
        }
    }

    private boolean pair(Soul a, Soul b, Soul x, Soul y) { return (a == x && b == y) || (a == y && b == x); }

    private void refresh(Player p) {
        int lv = num(p, "lv");
        if (!rolling.contains(p.getUniqueId())) p.getAttribute(Attribute.GRAVITY).setBaseValue(0.08);
        p.getAttribute(Attribute.MAX_HEALTH).setBaseValue(20 - num(p, "lost")); // lost negatif = hati tambahan, sampai 40 HP
        p.getAttribute(Attribute.KNOCKBACK_RESISTANCE).setBaseValue(active(p) && soul(p) == Soul.PERSEVERANCE ? 0.4 : 0);
        nametag(p);
    }

    @EventHandler public void join(PlayerJoinEvent e) {
        refresh(e.getPlayer());
        if (soul(e.getPlayer()) == null) msg(e.getPlayer(), "Ketik /soul roll untuk mendapatkan jiwamu!");
    }

    @EventHandler public void sneak(PlayerToggleSneakEvent e) {
        if (e.isSneaking()) sneakSince.put(e.getPlayer().getUniqueId(), System.currentTimeMillis());
        else sneakSince.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(ignoreCancelled = true)
    public void hunger(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && active(p) && soul(p) == Soul.KINDNESS
                && e.getFoodLevel() < p.getFoodLevel() && ThreadLocalRandom.current().nextBoolean())
            e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void bonus(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player d && slashing.contains(d.getUniqueId())) return;
        if (e.getDamager() instanceof Player j && active(j) && soul(j) == Soul.JUSTICE
                && e.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                && e.getEntity() instanceof LivingEntity t && t.hasPotionEffect(PotionEffectType.GLOWING))
            e.setDamage(e.getDamage() * 1.15); // dihitung sebelum pedang memberi glowing
        weaponHit(e);
        if (e.getDamager() instanceof Player p && active(p) && soul(p) == Soul.PATIENCE) {
            Long since = sneakSince.get(p.getUniqueId());
            if (since != null && System.currentTimeMillis() - since >= 3000) e.setDamage(e.getDamage() * 1.15);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void damage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !active(p)) return;
        if (downed.containsKey(p.getUniqueId()) || finishing.contains(p.getUniqueId())) return;
        Soul so = soul(p);
        if (so == Soul.INTEGRITY && e.getCause() == EntityDamageEvent.DamageCause.FALL) { e.setCancelled(true); return; }
        if (so != Soul.DETERMINATION || e.getFinalDamage() < p.getHealth() || left(p, "refuse") > 0) return;
        if (e.getCause() == EntityDamageEvent.DamageCause.VOID || e.getCause() == EntityDamageEvent.DamageCause.KILL) return;
        if (p.getInventory().getItemInMainHand().getType() == Material.TOTEM_OF_UNDYING
                || p.getInventory().getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING) return;
        e.setCancelled(true);
        p.setHealth(4);
        cooldown(p, "refuse", reduced(p, so.cooldown));
        if (awakened(p)) effect(p, PotionEffectType.RESISTANCE, 5, 0);
        burst(p, so);
        msg(p, "Tapi jiwamu menolak menyerah!");
        soulSfx(p, Soul.DETERMINATION);
        sfx(p, 0, Sound.ITEM_TOTEM_USE, 0.8f, 0.9f);
    }

    // ---------- knockout ----------
    private static final class Down {
        long until; UUID attacker; Block fake;
    }
    private final Map<UUID, Down> downed = new HashMap<>();
    private final Set<UUID> finishing = new HashSet<>();

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    public void knock(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || finishing.contains(p.getUniqueId())) return;
        var cause = e.getCause();
        if (cause == EntityDamageEvent.DamageCause.VOID || cause == EntityDamageEvent.DamageCause.KILL) return;
        if (downed.containsKey(p.getUniqueId())) { e.setCancelled(true); return; }
        if (e.getFinalDamage() < p.getHealth()) return;
        if (p.getInventory().getItemInMainHand().getType() == Material.TOTEM_OF_UNDYING
                || p.getInventory().getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING) return;
        e.setCancelled(true);
        Down d = new Down();
        d.until = System.currentTimeMillis() + 60_000;
        if (e instanceof EntityDamageByEntityEvent by) {
            if (by.getDamager() instanceof Player a) d.attacker = a.getUniqueId();
            else if (by.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player a) d.attacker = a.getUniqueId();
        }
        downed.put(p.getUniqueId(), d);
        p.setHealth(2);
        p.setFireTicks(0);
        p.leaveVehicle();
        p.closeInventory();
        p.setPose(Pose.SWIMMING, true);
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 1200, 3));
        msg(p, "Kamu knock! Tunggu diampuni, atau kamu mati dalam 60 detik.");
    }

    private void standUp(Player p) {
        Down d = downed.remove(p.getUniqueId());
        if (d == null) return;
        if (d.fake != null) p.sendBlockChange(d.fake.getLocation(), d.fake.getBlockData());
        p.setPose(Pose.STANDING, false);
        p.removePotionEffect(PotionEffectType.SLOWNESS);
    }

    private final Map<UUID, UUID> credit = new HashMap<>();

    private void finish(Player victim, Player killer) {
        standUp(victim);
        finishing.add(victim.getUniqueId());
        if (killer != null) credit.put(victim.getUniqueId(), killer.getUniqueId());
        if (killer != null)
            victim.damage(100000, org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.PLAYER_ATTACK)
                    .withCausingEntity(killer).withDirectEntity(killer).build());
        if (!victim.isDead()) victim.setHealth(0);
        finishing.remove(victim.getUniqueId());
    }

    private void downTick() {
        for (UUID u : new ArrayList<>(downed.keySet())) {
            Player p = Bukkit.getPlayer(u);
            Down d = downed.get(u);
            if (p == null || d == null) continue;
            if (p.getVehicle() != null) p.leaveVehicle();
            if (!p.getPassengers().isEmpty()) p.eject();
            if (p.getPose() != Pose.SWIMMING) p.setPose(Pose.SWIMMING, true);
            if (System.currentTimeMillis() >= d.until) {
                finish(p, d.attacker == null ? null : Bukkit.getPlayer(d.attacker));
                continue;
            }
            // blok palsu di atas badan supaya layar pemain sendiri juga merangkak
            Block above = p.getLocation().getBlock().getRelative(0, 1, 0);
            if (d.fake != null && !d.fake.equals(above)) p.sendBlockChange(d.fake.getLocation(), d.fake.getBlockData());
            if (above.getType().isAir()) {
                p.sendBlockChange(above.getLocation(), Material.BARRIER.createBlockData());
                d.fake = above;
            } else d.fake = null;
            subtitle(p, Component.text("KNOCK " + (d.until - System.currentTimeMillis()) / 1000 + "s", NamedTextColor.RED));
        }
    }

    @EventHandler
    public void execute(io.papermc.paper.event.player.PrePlayerAttackEntityEvent e) {
        Player p = e.getPlayer();
        if (downed.containsKey(p.getUniqueId())) { e.setCancelled(true); return; }
        if (!(e.getAttacked() instanceof Player t) || !downed.containsKey(t.getUniqueId())) return;
        e.setCancelled(true);
        if (p.isSneaking()) finish(t, p);
    }

    @EventHandler
    public void spare(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND || !p.isSneaking() || downed.containsKey(p.getUniqueId())) return;
        if (!(e.getRightClicked() instanceof Player t) || !downed.containsKey(t.getUniqueId())) return;
        e.setCancelled(true);
        standUp(t);
        t.setHealth(Math.min(6, t.getAttribute(Attribute.MAX_HEALTH).getValue()));
        msg(t, p.getName() + " mengampunimu.");
        gainMercy(p, t);
    }

    private void gainMercy(Player p, Player t) {
        if (soul(p) == null) return;
        long now = System.currentTimeMillis();
        String key = path(p, "spared." + t.getUniqueId());
        List<Long> times = new ArrayList<>(data.getLongList(key));
        times.removeIf(time -> now - time > 3_600_000);
        long wait = 60_000 - (now - data.getLong(path(p, "mercyAt")));
        if (times.size() >= 3) msg(p, mercyName(p) + " tidak bertambah: sudah 3 kali untuk " + t.getName() + " dalam 1 jam.");
        else if (wait > 0) msg(p, mercyName(p) + " tidak bertambah: tunggu " + (wait + 999) / 1000 + " detik.");
        else if (num(p, "mercy") >= 5) msg(p, mercyName(p) + " sudah maksimal (5).");
        else {
            times.add(now);
            data.set(key, times);
            set(p, "mercyAt", now);
            set(p, "mercy", num(p, "mercy") + 1);
            msg(p, mercyName(p) + " +1, sekarang " + num(p, "mercy"));
            save();
        }
    }

    // ===== knock tidak bisa dilepas dengan /sit atau menaiki orang (GSit) =====
    @EventHandler(priority = EventPriority.LOWEST)
    public void downCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!downed.containsKey(p.getUniqueId()) || p.isOp()) return;
        e.setCancelled(true);
        msg(p, "Kamu tidak bisa memakai command saat knock.");
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void downMount(org.bukkit.event.entity.EntityMountEvent e) {
        if (downed.containsKey(e.getEntity().getUniqueId()) || downed.containsKey(e.getMount().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void downUseEntity(PlayerInteractEntityEvent e) {
        if (downed.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST) public void downInteract(PlayerInteractEvent e) {
        if (downed.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void downDrop(PlayerDropItemEvent e) {
        if (downed.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void downHeal(EntityRegainHealthEvent e) {
        if (downed.containsKey(e.getEntity().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void downQuit(PlayerQuitEvent e) {
        Down d = downed.get(e.getPlayer().getUniqueId());
        if (d != null) finish(e.getPlayer(), d.attacker == null ? null : Bukkit.getPlayer(d.attacker));
    }

    // ---------- /soul give ----------
    private void give(CommandSender s, String[] a) {
        if (!s.isOp()) { s.sendMessage("Khusus admin."); return; }
        String usage = "/soul give <pemain> <fragment|heart|ore|shield|hammer|asgore|undyne|nama jiwa> [jumlah] atau pure <jiwa>";
        Player t = a.length > 2 ? Bukkit.getPlayerExact(a[1]) : null;
        if (t == null) { s.sendMessage(usage + " (pemain harus online)"); return; }
        String what = a[2].toLowerCase(Locale.ROOT);
        if (what.equals("pure")) {
            Soul so = a.length > 3 ? Arrays.stream(Soul.values()).filter(x -> x.name().equalsIgnoreCase(a[3])).findFirst().orElse(null) : null;
            if (so == null || so == Soul.MONSTER) { s.sendMessage("/soul give <pemain> pure <jiwa>"); return; }
            t.getInventory().addItem(pureSoul(so)).values().forEach(rest -> t.getWorld().dropItem(t.getLocation(), rest));
            s.sendMessage("Pure Soul " + so.title + " diberikan ke " + t.getName());
            return;
        }
        ItemStack it = switch (what) {
            case "fragment" -> fragment();
            case "heart" -> soulHeart();
            case "ore" -> item("soul_ore", Material.MUSHROOM_STEM, "Soul Fragment Ore");
            case "asgore" -> weaponItem(weapon("asgore_trident"));
            case "undyne" -> weaponItem(weapon("undyne_spear"));
            case "shield" -> krisShield();
            case "hammer" -> justiceHammer();
            default -> WEAPONS.stream().filter(w -> w.soul().name().equalsIgnoreCase(what))
                    .findFirst().map(this::weaponItem).orElse(null);
        };
        if (it == null) { s.sendMessage(usage); return; }
        int amount = 1;
        if (a.length > 3) {
            try { amount = Math.max(1, Math.min(64, Integer.parseInt(a[3]))); }
            catch (NumberFormatException ex) { s.sendMessage(usage); return; }
        }
        if (isWeapon(id(it))) bind(it, t.getUniqueId());
        for (int i = 0; i < amount; i++)
            t.getInventory().addItem(it.clone()).values().forEach(rest -> t.getWorld().dropItem(t.getLocation(), rest));
        s.sendMessage("Diberikan " + amount + "x " + what + " ke " + t.getName());
    }

    @EventHandler(ignoreCancelled = true)
    public void placeOre(BlockPlaceEvent e) {
        if (!"soul_ore".equals(id(e.getItemInHand()))) return;
        Block b = e.getBlockPlaced();
        later(1, () -> {
            if (b.getType() != Material.MUSHROOM_STEM) return;
            b.setBlockData(oreData(), false);
            Set<String> set = ores(b.getChunk());
            set.add(spot(b));
            storeOres(b.getChunk(), set);
        });
    }

    // ---------- loot struktur ----------
    private void addLoot(java.util.Collection<ItemStack> loot) {
        var r = ThreadLocalRandom.current();
        if (r.nextInt(100) < 25) loot.add(fragment());
        if (r.nextInt(100) < 8) loot.add(soulHeart());
    }

    @EventHandler(ignoreCancelled = true)
    public void chestLoot(org.bukkit.event.world.LootGenerateEvent e) {
        String key = e.getLootTable().getKey().getKey();
        if (key.startsWith("chests/ancient_city") || key.startsWith("chests/trial_chambers")) addLoot(e.getLoot());
    }

    @EventHandler(ignoreCancelled = true)
    public void vaultLoot(BlockDispenseLootEvent e) { // Vault di Trial Chamber
        if (e.getBlock().getType() != Material.VAULT) return;
        List<ItemStack> loot = new ArrayList<>(e.getDispensedLoot());
        addLoot(loot);
        e.setDispensedLoot(loot);
    }

    // ---------- Soul Fragment Ore ----------
    // memakai satu bentuk mushroom stem yang jarang; posisinya juga dicatat di chunk
    private org.bukkit.block.data.BlockData oreData() {
        var data = (org.bukkit.block.data.MultipleFacing) Material.MUSHROOM_STEM.createBlockData();
        for (var face : data.getAllowedFaces())
            data.setFace(face, face == org.bukkit.block.BlockFace.EAST || face == org.bukkit.block.BlockFace.WEST
                    || face == org.bukkit.block.BlockFace.UP);
        return data;
    }

    private Set<String> ores(Chunk c) {
        String saved = c.getPersistentDataContainer().getOrDefault(new NamespacedKey(this, "ores"), PersistentDataType.STRING, "");
        return new HashSet<>(Arrays.asList(saved.split(";")));
    }

    private void storeOres(Chunk c, Set<String> set) {
        c.getPersistentDataContainer().set(new NamespacedKey(this, "ores"), PersistentDataType.STRING, String.join(";", set));
    }

    private String spot(Block b) { return b.getX() + "," + b.getY() + "," + b.getZ(); }

    @EventHandler
    public void generateOre(org.bukkit.event.world.ChunkLoadEvent e) {
        if (!e.isNewChunk() || e.getWorld().getEnvironment() != World.Environment.NETHER) return;
        Chunk c = e.getChunk();
        later(1, () -> {
            var r = ThreadLocalRandom.current();
            if (!c.isLoaded() || r.nextInt(100) >= 35) return; // 35% chunk punya ore
            int wanted = r.nextInt(1, 3), placed = 0;
            Set<String> set = ores(c);
            for (int tries = 0; tries < 80 && placed < wanted; tries++) {
                Block b = c.getBlock(r.nextInt(16), r.nextInt(32, 100), r.nextInt(16));
                if (b.getBiome() != org.bukkit.block.Biome.SOUL_SAND_VALLEY) continue;
                Material m = b.getType();
                if (m != Material.SOUL_SAND && m != Material.SOUL_SOIL && m != Material.NETHERRACK && m != Material.BASALT) continue;
                if (!b.getRelative(0, 1, 0).getType().isAir()) continue; // di permukaan supaya bisa ditemukan
                b.setBlockData(oreData(), false);
                set.add(spot(b));
                placed++;
            }
            storeOres(c, set);
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void mineOre(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (b.getType() != Material.MUSHROOM_STEM) return;
        Set<String> set = ores(b.getChunk());
        if (!set.remove(spot(b))) return;
        storeOres(b.getChunk(), set);
        e.setDropItems(false);
        String tool = e.getPlayer().getInventory().getItemInMainHand().getType().name();
        if (e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        if (tool.equals("IRON_PICKAXE") || tool.equals("DIAMOND_PICKAXE") || tool.equals("NETHERITE_PICKAXE")) {
            b.getWorld().dropItemNaturally(b.getLocation(), fragment());
            e.setExpToDrop(5);
            b.getWorld().playSound(b.getLocation(), Sound.BLOCK_AMETHYST_CLUSTER_BREAK, 1, 0.8f);
        } else msg(e.getPlayer(), "Butuh pickaxe besi atau lebih baik. Ore hancur.");
    }

    // ---------- LV, Mercy, retakan ----------
    @EventHandler
    public void death(PlayerDeathEvent e) {
        Player v = e.getPlayer();
        UUID credited = credit.remove(v.getUniqueId());
        Down fallen = downed.get(v.getUniqueId());
        if (credited == null && fallen != null) credited = fallen.attacker; // mati saat knock
        standUp(v);
        Player k = credited != null ? Bukkit.getPlayer(credited) : v.getKiller();
        if (soul(v) != null) {
            set(v, "cracks", Math.min(3, num(v, "cracks") + 1));
            set(v, "lv", Math.max(0, num(v, "lv") - 1));
            set(v, "mercy", Math.max(0, num(v, "mercy") - 1));
            set(v, "lost", Math.min(10, num(v, "lost") + 1)); // tiap mati -setengah hati, paling banyak 5 hati
        }
        if (k != null && k != v) {
            String key = k.getUniqueId() + ":" + v.getUniqueId();
            long now = System.currentTimeMillis();
            boolean counted = now - killTimes.getOrDefault(key, 0L) > 3_600_000; // anti-farm
            if (counted) {
                killTimes.put(key, now);
                v.getWorld().dropItemNaturally(v.getLocation(), soulHeart());
            }
            if (counted && active(k) && soul(k) == Soul.MONSTER)
                effect(k, PotionEffectType.REGENERATION, 6, 1); // sekitar 2-3 hati
            if (soul(k) != null) {
                if (counted) set(k, "lv", Math.min(5, num(k, "lv") + 1));
                set(k, "mercy", Math.max(0, num(k, "mercy") - 1));
                set(k, "minutes", 0);
                refresh(k);
                msg(k, counted ? "Kamu membunuh " + v.getName() + ". " + lvName(k) + " sekarang " + num(k, "lv")
                        : lvName(k) + " tidak bertambah: " + v.getName() + " sudah kamu bunuh dalam 1 jam terakhir.");
            }
        }
        if (soul(v) != null && num(v, "cracks") >= 3)
            later(40, () -> {
                if (v.isOnline()) v.sendMessage(Component.text("[Soul] JIWAMU RETAK 3/3! Semua pasif dan skill terkunci. "
                        + "Perbaiki dengan Soul Fragment (klik kanan).", NamedTextColor.RED));
            });
        save();
    }

    @EventHandler public void respawn(PlayerRespawnEvent e) {
        Bukkit.getScheduler().runTask(this, () -> refresh(e.getPlayer()));
    }

    private void mercyTick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location now = p.getLocation(), before = lastSeen.put(p.getUniqueId(), now);
            if (soul(p) == null || before == null || before.equals(now)) continue; // AFK
            if (route(p).equals("genocide") || num(p, "lv") > 0 || num(p, "mercy") >= 5) continue; // hanya yang LV/Dread-nya 0
            int m = num(p, "minutes") + 1;
            int need = getConfig().getInt("menit-mercy-otomatis", 180) / (route(p).equals("pacifist") ? 2 : 1);
            if (m >= Math.max(1, need)) {
                m = 0;
                set(p, "mercy", Math.min(5, num(p, "mercy") + 1));
                msg(p, mercyName(p) + " sekarang " + num(p, "mercy"));
            }
            set(p, "minutes", m);
        }
    }
}
