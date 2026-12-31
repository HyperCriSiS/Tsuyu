package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The order of the checks in the source of the server: the caller is checked before its call is read. */
public class CallerChecksTest {

    private static String source(String name) throws Exception {
        return new String(Files.readAllBytes(Paths.get("src/main/java/rikka/shizuku/server/" + name)), StandardCharsets.UTF_8);
    }

    @Test
    public void everyManagerTransactionChecksTheCallerBeforeItReadsTheCall() throws Exception {
        String[] branches = source("ShizukuService.java").split("code == ServerConstants\\.BINDER_TRANSACTION_");
        assertTrue(branches.length > 8);
        for (int i = 1; i < branches.length; i++) {
            String branch = branches[i].split("return true;")[0];
            int check = branch.indexOf("enforceManagerPermission(");
            int read = branch.indexOf("data.read");
            int create = branch.indexOf("data.create");
            assertTrue(branch, check >= 0);
            assertTrue(branch, read < 0 || check < read);
            assertTrue(branch, create < 0 || check < create);
            // A manager of another user may not ask about every app.
            int uid = branch.indexOf("int uid = data.readInt();");
            assertTrue(branch, uid < 0 || uid < branch.indexOf("enforceManagerFor("));
        }
    }

    @Test
    public void theBinderOfACallerIsOnlyReadAfterItsPermissionWasChecked() throws Exception {
        String source = source("ShizukuService.java");
        String onTransact = source.substring(source.indexOf("public boolean onTransact("));
        int check = onTransact.indexOf("enforceCallingPermission(");
        assertTrue(check >= 0 && check < onTransact.indexOf("peekTarget(data)"));
    }

    @Test
    public void everyCallOfTheTsuyuServiceChecksTheCallerFirst() throws Exception {
        String[] methods = source("TsuyuService.java").split("@Override");
        assertTrue(methods.length > 10);
        for (int i = 1; i < methods.length; i++) {
            // Not a call of the interface but the way to all of them.
            if (methods[i].contains("public boolean onTransact(")) continue;
            String body = methods[i].substring(methods[i].indexOf('{') + 1).trim();
            // installPackage closes the files it got also when the caller is refused.
            if (body.startsWith("try {")) {
                body = body.substring("try {".length()).trim();
            }
            // addEventListener picks the scope by the stream first.
            assertTrue(body, body.startsWith("service.enforceTsuyu(") || body.startsWith("if (stream == "));
        }
    }

    /** The user takes a scope away by its name, and docs/developer-api.md tells developers which one they need. */
    @Test
    public void everyOperationAsksForTheScopeOfItsTable() throws Exception {
        Map<String, String> table = new TreeMap<>();
        for (String[] row : new String[][]{
                {"SCOPE_PACKAGES", "setAppEnabled", "setPackagesSuspended", "forceStop", "setAppHidden", "setComponentEnabled"},
                {"SCOPE_INSTALL", "installPackage", "uninstallPackage", "installExistingPackage"},
                {"SCOPE_APP_DATA", "clearAppData", "clearAppCache"},
                {"SCOPE_APP_OPS", "setAppOpMode"},
                {"SCOPE_PERMISSIONS", "grantRuntimePermission", "revokeRuntimePermission"},
                {"SCOPE_SETTINGS", "putSetting"},
                {"SCOPE_EVENT_PACKAGES", "addEventListener:packages"},
                {"SCOPE_EVENT_APP_OPS", "addEventListener:appops"}}) {
            for (int i = 1; i < row.length; i++) table.put(row[i], row[0]);
        }
        Map<String, String> asked = new TreeMap<>();
        Matcher checks = Pattern.compile("enforceTsuyu\\(\"([\\w:]+)\", TsuyuConstants\\.(\\w+)").matcher(source("TsuyuService.java"));
        while (checks.find()) asked.put(checks.group(1), checks.group(2));
        assertEquals(table, asked);
    }

    /** A local binder would be called as the server itself, past the scopes and the manager check. */
    @Test
    public void transactRefusesABinderOfTheServerBeforeItTouchesIt() throws Exception {
        String source = new String(Files.readAllBytes(Paths.get(
                "../api/server-shared/src/main/java/rikka/shizuku/server/Service.java")), StandardCharsets.UTF_8);
        String transactRemote = source.substring(source.indexOf("void transactRemote("), source.indexOf("public final int getVersion()"));
        int refuse = transactRemote.indexOf("if (targetBinder instanceof Binder) {");
        assertTrue(refuse >= 0);
        assertTrue(transactRemote.substring(refuse).split("}")[0].contains("throw new SecurityException("));
        assertTrue(refuse < transactRemote.indexOf("targetBinder.getInterfaceDescriptor()"));
        assertTrue(refuse < transactRemote.indexOf("targetBinder.transact("));
        // The only place where the server calls a binder an app chose with its own identity.
        assertTrue(source.indexOf("clearCallingIdentity()") == source.lastIndexOf("clearCallingIdentity()"));
    }

    /** Without an exception in the reply the app would take the call for done. */
    @Test
    public void transactTellsTheAppOfACallThatCouldNotBeCopied() throws Exception {
        String source = new String(Files.readAllBytes(Paths.get(
                "../api/server-shared/src/main/java/rikka/shizuku/server/Service.java")), StandardCharsets.UTF_8);
        String failed = source.substring(source.indexOf("newData.appendFrom(")).split("catch \\(Throwable tr\\) \\{")[1];
        assertTrue(failed, failed.split("}")[0].contains("throw new IllegalStateException("));
    }

    /** The manager takes a call on its proof binder as the word of the server, so no app may cause one. */
    @Test
    public void onlyTheServerItselfCallsTheProofOfTheManager() throws Exception {
        String shared = new String(Files.readAllBytes(Paths.get(
                "../api/server-shared/src/main/java/rikka/shizuku/server/Service.java")), StandardCharsets.UTF_8);
        String transactRemote = shared.substring(shared.indexOf("void transactRemote("), shared.indexOf("public final int getVersion()"));
        int refuse = transactRemote.indexOf("if (PROOF_DESCRIPTOR.equals(targetBinder.getInterfaceDescriptor())) {");
        assertTrue(refuse >= 0);
        assertTrue(transactRemote.substring(refuse).split("}")[0].contains("throw new SecurityException("));
        assertTrue(refuse < transactRemote.indexOf("targetBinder.transact("));

        // The apps know the server by its call on their callbacks in the same way.
        int callbacks = transactRemote.indexOf("if (CLIENT_CALLBACKS.contains(targetBinder.getInterfaceDescriptor())) {");
        assertTrue(callbacks >= 0);
        assertTrue(transactRemote.substring(callbacks).split("}")[0].contains("throw new SecurityException("));
        assertTrue(callbacks < transactRemote.indexOf("targetBinder.transact("));
        for (Class<?> callback : new Class<?>[]{moe.shizuku.server.IShizukuApplication.class,
                moe.shizuku.server.IShizukuServiceConnection.class, moe.shizuku.server.ITsuyuEventListener.class}) {
            assertTrue(shared.contains('"' + callback.getName() + '"'));
        }

        // Nothing else of the server writes the descriptor, and the one call is for the manager alone.
        String source = source("ShizukuService.java");
        int write = source.indexOf("writeInterfaceToken(PROOF_DESCRIPTOR)");
        assertTrue(write >= 0 && source.indexOf("PROOF_DESCRIPTOR") == source.lastIndexOf("PROOF_DESCRIPTOR"));
        int check = source.lastIndexOf("enforceManagerPermission(\"proveServer\")", write);
        assertTrue(check >= 0 && write - check < 300);
    }

    /** Profiles stay apart: every operation on a user hands that user to the check of the caller. */
    @Test
    public void everyOperationOnAUserChecksThatItIsTheUserOfTheCaller() throws Exception {
        String[] methods = source("TsuyuService.java").split("@Override");
        int checked = 0;
        for (int i = 1; i < methods.length; i++) {
            String signature = methods[i].substring(0, methods[i].indexOf('{'));
            if (signature.contains("int userId")) {
                String check = methods[i].substring(methods[i].indexOf('{') + 1).trim();
                check = (check.startsWith("try {") ? check.substring("try {".length()).trim() : check).split(";")[0];
                assertTrue(check, check.startsWith("service.enforceTsuyu(") && check.endsWith(", userId)"));
                checked++;
            }
        }
        assertTrue(checked >= 7);
    }

    /** The manager trusts a call as shell only with the token, so every call of the server must carry it. */
    @Test
    public void everyCallToTheManagerCarriesTheCallToken() throws Exception {
        String source = source("ShizukuService.java");
        for (String call : new String[]{"ServerConstants.PROVIDER_METHOD_USAGE, null, extras)",
                "ServerConstants.PROVIDER_METHOD_IDLE_STOP, null, extras)", "putExtra(\"applicationInfo\", ai)"}) {
            int at = source.indexOf(call);
            assertTrue(call, at >= 0 && at == source.lastIndexOf(call));
            int token = source.lastIndexOf("(ServerConstants.EXTRA_CALL_TOKEN, CALL_TOKEN)", at);
            assertTrue(call, token >= 0 && at - token < 1000);
        }
    }
}
