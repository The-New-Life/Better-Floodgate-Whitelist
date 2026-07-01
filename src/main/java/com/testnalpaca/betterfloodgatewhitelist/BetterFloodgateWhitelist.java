package com.testnalpaca.betterfloodgatewhitelist;

import com.testnalpaca.betterfloodgatewhitelist.listeners.PlayerListener;
import com.testnalpaca.betterfloodgatewhitelist.managers.PluginManager;
import com.testnalpaca.betterfloodgatewhitelist.utils.Utils;
import org.bukkit.Bukkit;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BetterFloodgateWhitelist extends JavaPlugin {
    private static final Pattern FLOODGATE_UID_PATTERN = Pattern.compile("\"floodgateuid\"\\s*:\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern JSON_OBJECT_PATTERN = Pattern.compile("\\{([^}]*)\\}", Pattern.DOTALL);
    private static final Pattern JSON_FIELD_PATTERN = Pattern.compile("\"%s\"\\s*:\\s*\"([^\"]+)\"");

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private boolean debugEnabled;

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            reloadConfig();
            debugEnabled = getConfig().getBoolean("debug", false);

            PluginManager.getInstance().initialize();
            getServer().getPluginManager().registerEvents(new PlayerListener(), this);
            getLogger().info("Better Floodgate Whitelist has been enabled!");
        } catch (Exception e) {
            getLogger().severe("Failed to enable Better Floodgate Whitelist: " + e.getMessage());
            e.printStackTrace();
        }
    }

    @Override
    public void onDisable() {
        getLogger().info("Better Floodgate Whitelist has been disabled!");
    }

    private void debug(String message) {
        if (debugEnabled) {
            getLogger().info("[DEBUG] " + message);
        }
    }

    private enum OperationResult {
        SUCCESS,
        ALREADY_EXISTS,
        NOT_FOUND,
        WRITE_FAILED
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (sender instanceof org.bukkit.entity.Player player && !player.isOp() && !player.hasPermission("betterfloodgatewhitelist.add") && !player.hasPermission("betterfloodgatewhitelist.remove")) {
            sender.sendMessage(Utils.colorize("<red>You do not have permission to use this command."));
            return true;
        }

        if (args.length != 2) {
            sender.sendMessage(Utils.colorize("<red>Usage: /%s <add|remove> <player_name>".formatted(label)));
            return true;
        }

        String action = args[0].toLowerCase();
        if (!action.equals("add") && !action.equals("remove")) {
            sender.sendMessage(Utils.colorize("<red>Usage: /%s <add|remove> <player_name>".formatted(label)));
            return true;
        }

        String inputName = args[1];
        String lookupName = inputName.startsWith(".") ? inputName.substring(1) : inputName;
        String outputName = inputName.startsWith(".") ? inputName : "." + inputName;

        sender.sendMessage(Utils.colorize("&eLooking up Bedrock account for %s...".formatted(lookupName)));

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            Optional<String> maybeUuid = lookupFloodgateUid(lookupName);
            if (maybeUuid.isEmpty()) {
                Bukkit.getScheduler().runTask(this, () -> sender.sendMessage(Utils.colorize("&cCould not lookup Bedrock account for %s.".formatted(lookupName))));
                return;
            }

            String uuid = maybeUuid.get();
            if (action.equals("add") && sender instanceof org.bukkit.entity.Player player && !player.isOp() && !player.hasPermission("betterfloodgatewhitelist.add")) {
                Bukkit.getScheduler().runTask(this, () -> sender.sendMessage(Utils.colorize("<red>You do not have permission to add whitelist entries.")));
                return;
            }
            if (action.equals("remove") && sender instanceof org.bukkit.entity.Player player && !player.isOp() && !player.hasPermission("betterfloodgatewhitelist.remove")) {
                Bukkit.getScheduler().runTask(this, () -> sender.sendMessage(Utils.colorize("<red>You do not have permission to remove whitelist entries.")));
                return;
            }

            OperationResult result = action.equals("add")
                    ? addWhitelistEntry(uuid, outputName)
                    : removeWhitelistEntry(uuid, outputName);

            if (result != OperationResult.SUCCESS) {
                Bukkit.getScheduler().runTask(this, () -> {
                    if (action.equals("add")) {
                        sender.sendMessage(Utils.colorize(result == OperationResult.ALREADY_EXISTS
                                ? "&cThat account is already whitelisted."
                                : "&cCould not add that account to the whitelist file."));
                    } else {
                        sender.sendMessage(Utils.colorize(result == OperationResult.NOT_FOUND
                                ? "&cThat account is not present in the whitelist."
                                : "&cCould not remove that account from the whitelist file."));
                    }
                });
                return;
            }

            Bukkit.getScheduler().runTask(this, () -> {
                sender.sendMessage(Utils.colorize(action.equals("add")
                        ? "&aAdded %s to whitelist.".formatted(outputName)
                        : "&aRemoved %s from whitelist.".formatted(outputName)));
                if (!reloadVanillaWhitelist()) {
                    debug("Vanilla whitelist reload failed.");
                }
            });
        });

        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (sender instanceof org.bukkit.entity.Player player && !player.isOp() && !player.hasPermission("betterfloodgatewhitelist.add") && !player.hasPermission("betterfloodgatewhitelist.remove")) {
            return List.of();
        }

        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            List<String> suggestions = new ArrayList<>();
            if ((!(sender instanceof org.bukkit.entity.Player) || ((org.bukkit.entity.Player) sender).isOp() || sender.hasPermission("betterfloodgatewhitelist.add")) && "add".startsWith(prefix)) {
                suggestions.add("add");
            }
            if ((!(sender instanceof org.bukkit.entity.Player) || ((org.bukkit.entity.Player) sender).isOp() || sender.hasPermission("betterfloodgatewhitelist.remove")) && "remove".startsWith(prefix)) {
                suggestions.add("remove");
            }
            return suggestions;
        }
        return List.of();
    }

    private Optional<String> lookupFloodgateUid(String playerName) {
        try {
            String encodedName = URLEncoder.encode(playerName, StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.mccompanion.net/api/lookup/bedrock/" + encodedName))
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                getLogger().warning("Floodgate lookup request failed with status " + response.statusCode());
                return Optional.empty();
            }

            Matcher matcher = FLOODGATE_UID_PATTERN.matcher(response.body());
            if (matcher.find()) {
                return Optional.of(matcher.group(1));
            }

            getLogger().warning("Floodgate lookup response did not contain a floodgateuid for " + playerName);
            return Optional.empty();
        } catch (IOException | InterruptedException e) {
            getLogger().warning("Failed to lookup Floodgate UID: " + e.getMessage());
            return Optional.empty();
        }
    }

    private OperationResult addWhitelistEntry(String uuid, String name) {
        List<File> whitelistFiles = getWhitelistFiles();
        debug("Using whitelist file(s): " + whitelistFiles);
        List<WhitelistEntry> entries = readAllWhitelistEntries(whitelistFiles);

        for (WhitelistEntry entry : entries) {
            if (entry.uuid.equalsIgnoreCase(uuid)
                    || entry.name.equalsIgnoreCase(name)
                    || entry.name.equalsIgnoreCase(name.startsWith(".") ? name.substring(1) : "." + name)) {
                return OperationResult.ALREADY_EXISTS;
            }
        }

        entries.add(new WhitelistEntry(uuid, name));
        boolean written = writeWhitelistEntriesToAll(whitelistFiles, entries);
        if (!written) {
            getLogger().warning("Failed to write whitelist file(s): " + whitelistFiles);
        }
        return written ? OperationResult.SUCCESS : OperationResult.WRITE_FAILED;
    }

    private OperationResult removeWhitelistEntry(String uuid, String name) {
        List<File> whitelistFiles = getWhitelistFiles();
        debug("Using whitelist file(s): " + whitelistFiles);
        List<WhitelistEntry> entries = readAllWhitelistEntries(whitelistFiles);
        boolean removed = false;

        Iterator<WhitelistEntry> iterator = entries.iterator();
        while (iterator.hasNext()) {
            WhitelistEntry entry = iterator.next();
            if (entry.uuid.equalsIgnoreCase(uuid)
                    || entry.name.equalsIgnoreCase(name)
                    || entry.name.equalsIgnoreCase(name.startsWith(".") ? name.substring(1) : "." + name)) {
                iterator.remove();
                removed = true;
            }
        }

        if (!removed) {
            return OperationResult.NOT_FOUND;
        }

        boolean written = writeWhitelistEntriesToAll(whitelistFiles, entries);
        if (!written) {
            getLogger().warning("Failed to write whitelist file(s): " + whitelistFiles);
        }
        return written ? OperationResult.SUCCESS : OperationResult.WRITE_FAILED;
    }

    private List<File> getWhitelistFiles() {
        List<File> files = new ArrayList<>();
        Plugin floodgatePlugin = getFloodgatePlugin();
        if (floodgatePlugin != null) {
            addUniqueFile(files, new File(floodgatePlugin.getDataFolder(), "whitelist.json"));
        }

        File pluginsDir = getDataFolder().getParentFile();
        if (pluginsDir != null) {
            addUniqueFile(files, new File(pluginsDir, "Floodgate/whitelist.json"));
            if (pluginsDir.getName().equalsIgnoreCase("plugins")) {
                File serverRoot = pluginsDir.getParentFile();
                if (serverRoot != null) {
                    addUniqueFile(files, new File(serverRoot, "whitelist.json"));
                }
            }
        }

        addUniqueFile(files, new File("whitelist.json"));
        if (files.isEmpty()) {
            files.add(new File("whitelist.json"));
        }

        return files;
    }

    private void addUniqueFile(List<File> files, File file) {
        if (files.stream().noneMatch(existing -> existing.getAbsolutePath().equals(file.getAbsolutePath()))) {
            files.add(file);
        }
    }

    private List<WhitelistEntry> readAllWhitelistEntries(List<File> files) {
        List<WhitelistEntry> entries = new ArrayList<>();
        for (File file : files) {
            for (WhitelistEntry entry : readWhitelistEntries(file)) {
                boolean exists = false;
                for (WhitelistEntry existing : entries) {
                    if (existing.uuid.equalsIgnoreCase(entry.uuid)
                            || existing.name.equalsIgnoreCase(entry.name)) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) {
                    entries.add(entry);
                }
            }
        }
        return entries;
    }

    private boolean writeWhitelistEntriesToAll(List<File> files, List<WhitelistEntry> entries) {
        boolean allWritten = true;
        for (File file : files) {
            boolean written = writeWhitelistEntries(file, entries);
            if (!written) {
                allWritten = false;
            }
        }
        return allWritten;
    }

    private boolean reloadVanillaWhitelist() {
        try {
            getServer().reloadWhitelist();
            return true;
        } catch (Exception e) {
            debug("Failed to reload vanilla whitelist: " + e.getMessage());
            return false;
        }
    }

    private Plugin getFloodgatePlugin() {
        Plugin plugin = getServer().getPluginManager().getPlugin("Floodgate");
        if (plugin == null) {
            plugin = getServer().getPluginManager().getPlugin("floodgate");
        }
        return plugin;
    }

    private List<WhitelistEntry> readWhitelistEntries(File file) {
        List<WhitelistEntry> entries = new ArrayList<>();
        if (!file.exists()) {
            return entries;
        }

        try {
            String content = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            Matcher objectMatcher = JSON_OBJECT_PATTERN.matcher(content);
            while (objectMatcher.find()) {
                String objectText = objectMatcher.group(1);
                String uuid = extractField(objectText, "uuid");
                String name = extractField(objectText, "name");
                if (uuid != null && name != null) {
                    entries.add(new WhitelistEntry(uuid, name));
                }
            }
        } catch (IOException e) {
            getLogger().warning("Failed to read whitelist file: " + e.getMessage());
        }

        return entries;
    }

    private String extractField(String objectText, String fieldName) {
        Pattern fieldPattern = Pattern.compile("\"" + Pattern.quote(fieldName) + "\"\\s*:\\s*\"([^\"]+)\"");
        Matcher matcher = fieldPattern.matcher(objectText);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    private boolean writeWhitelistEntries(File file, List<WhitelistEntry> entries) {
        try {
            if (file.getParentFile() != null) {
                file.getParentFile().mkdirs();
            }

            StringBuilder builder = new StringBuilder();
            builder.append("[").append(System.lineSeparator());
            for (int i = 0; i < entries.size(); i++) {
                WhitelistEntry entry = entries.get(i);
                builder.append("  {").append(System.lineSeparator());
                builder.append("    \"uuid\": \"").append(entry.uuid).append("\",").append(System.lineSeparator());
                builder.append("    \"name\": \"").append(entry.name).append("\"").append(System.lineSeparator());
                builder.append("  }");
                if (i < entries.size() - 1) {
                    builder.append(",");
                }
                builder.append(System.lineSeparator());
            }
            builder.append("]").append(System.lineSeparator());

            Files.writeString(file.toPath(), builder.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            return true;
        } catch (IOException e) {
            getLogger().warning("Failed to write whitelist file: " + e.getMessage());
            return false;
        }
    }

    private static final class WhitelistEntry {
        private final String uuid;
        private final String name;

        private WhitelistEntry(String uuid, String name) {
            this.uuid = uuid;
            this.name = name;
        }
    }
}
