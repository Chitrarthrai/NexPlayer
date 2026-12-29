package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** Guard: TV Remote pages — paired-TV store format, swipe math,
 *  Add-TV button style/placement, pairing dialog shape, device
 *  menu, apps panel, pill fade, theme-attrs-only surfaces. */
public class RemoteUiGuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    // ---- store format (pure) -----------------------------------

    private static final String PIN64 =
            "0123456789abcdef0123456789abcdef"
                    + "0123456789abcdef0123456789abcdef";

    @Test public void storeRoundTrip() {
        List<RemoteStoreChunk.Tv> tvs = Arrays.asList(
                new RemoteStoreChunk.Tv("Living Room TV",
                        "192.168.1.50", PIN64),
                new RemoteStoreChunk.Tv("Bed\troom\nTV\\x",
                        "10.0.0.9",
                        "fedcba9876543210fedcba9876543210"
                                + "fedcba9876543210"
                                + "fedcba9876543210"));
        List<RemoteStoreChunk.Tv> back =
                RemoteStoreChunk.decode(RemoteStoreChunk.encode(tvs));
        assertEquals(2, back.size());
        assertEquals("Living Room TV", back.get(0).name);
        assertEquals("192.168.1.50", back.get(0).host);
        assertEquals(PIN64, back.get(0).pin);
        assertEquals("Bed room TV\\x", back.get(1).name); // control chars sanitized
        assertEquals("10.0.0.9", back.get(1).host);
        assertTrue(RemoteStoreChunk.decode("").isEmpty());
        assertTrue(RemoteStoreChunk.decode(null).isEmpty());
        assertTrue(RemoteStoreChunk.decode("garbage").isEmpty());
    }

    @Test public void storeRecordGate() {
        // Private host + exactly-32-byte pin, nothing else.
        assertTrue(RemoteStoreChunk.validRecord("192.168.1.50", PIN64));
        assertTrue(RemoteStoreChunk.validRecord("10.0.0.9", PIN64));
        assertFalse(RemoteStoreChunk.validRecord("8.8.8.8", PIN64));
        assertFalse(RemoteStoreChunk.validRecord("tv.local", PIN64));
        assertFalse(RemoteStoreChunk.validRecord("192.168.1.50", ""));
        assertFalse(RemoteStoreChunk.validRecord("192.168.1.50", "ab12"));
        assertFalse(RemoteStoreChunk.validRecord(
                "192.168.1.50", PIN64 + "ab"));
        assertFalse(RemoteStoreChunk.validRecord(null, PIN64));
        // Decode drops gated-out records instead of surfacing them.
        String raw = "Good\t192.168.1.50\t" + PIN64
                + "\nPublic\t8.8.8.8\t" + PIN64
                + "\nShortPin\t192.168.1.51\tab12";
        List<RemoteStoreChunk.Tv> back = RemoteStoreChunk.decode(raw);
        assertEquals(1, back.size());
        assertEquals("Good", back.get(0).name);
    }

    // ---- swipe math (pure) -------------------------------------

    @Test public void keyboardPageAutoPopsAndDoneRidesIme()
            throws Exception {
        String pad = read(
                "src/main/java/neel/nex/player/RemotePadChunk.java");
        assertFalse(pad.contains("keyboardDialog"));
        assertTrue(pad.contains("WindowInsetsCompat.Type.ime()"));
        assertTrue(pad.contains("WindowInsetsAnimationCompat"));
        assertTrue(pad.contains("applyKeyboardInset"));
        String layout = read(
                "src/main/res/layout/activity_remote.xml");
        // Done bottom-right on the full typing page.
        assertTrue(layout.contains("remoteKeyboardDone"));
        assertTrue(layout.contains("bottom|end"));
        assertTrue(layout.contains("remoteTypingPage"));
    }

    // ---- Wake-on-LAN (pure) ------------------------------------

    @Test public void wakeMacParseAndPacket() {
        byte[] mac = RemoteWakeChunk.parseMac("AA:BB:CC:DD:EE:FF");
        assertEquals(6, mac.length);
        assertEquals((byte) 0xAA, mac[0]);
        assertEquals((byte) 0xFF, mac[5]);
        // Dash / dot / bare forms, case-insensitive.
        assertEquals("AA:BB:CC:DD:EE:FF",
                RemoteWakeChunk.formatMac("aa-bb-cc-dd-ee-ff"));
        assertEquals("AA:BB:CC:DD:EE:FF",
                RemoteWakeChunk.formatMac("aabb.ccdd.eeff"));
        assertEquals("AA:BB:CC:DD:EE:FF",
                RemoteWakeChunk.formatMac("aabbccddeeff"));
        // Rejected: garbage, short, broadcast, multicast, zero.
        assertEquals(null, RemoteWakeChunk.parseMac("not a mac"));
        assertEquals(null, RemoteWakeChunk.parseMac("AA:BB:CC"));
        assertEquals(null,
                RemoteWakeChunk.parseMac("FF:FF:FF:FF:FF:FF"));
        assertEquals(null,
                RemoteWakeChunk.parseMac("01:00:5E:00:00:01"));
        assertEquals(null,
                RemoteWakeChunk.parseMac("00:00:00:00:00:00"));
        assertEquals(null, RemoteWakeChunk.parseMac(null));
        assertEquals("", RemoteWakeChunk.formatMac("junk"));
        // Magic packet: 6xFF + MAC x16 = 102 bytes.
        byte[] packet = RemoteWakeChunk.magicPacket(mac);
        assertEquals(102, packet.length);
        for (int i = 0; i < 6; i++) assertEquals((byte) 0xFF, packet[i]);
        for (int r = 0; r < 16; r++) {
            for (int i = 0; i < 6; i++) {
                assertEquals(mac[i], packet[6 + r * 6 + i]);
            }
        }
        // Subnet broadcast only for private hosts.
        assertEquals("192.168.1.255",
                RemoteWakeChunk.subnetBroadcast("192.168.1.50"));
        assertEquals(null, RemoteWakeChunk.subnetBroadcast("8.8.8.8"));
        assertEquals(null, RemoteWakeChunk.subnetBroadcast("tv.local"));
    }

    @Test public void storeMacRoundTripAndLegacyDecode() {
        List<RemoteStoreChunk.Tv> tvs = Arrays.asList(
                new RemoteStoreChunk.Tv("Living Room TV",
                        "192.168.1.50", PIN64, "aa:bb:cc:dd:ee:ff"));
        List<RemoteStoreChunk.Tv> back =
                RemoteStoreChunk.decode(RemoteStoreChunk.encode(tvs));
        assertEquals(1, back.size());
        assertEquals("AA:BB:CC:DD:EE:FF", back.get(0).mac);
        // Pre-WoL 3-field records decode with no MAC.
        String legacy = "Old TV\t192.168.1.51\t" + PIN64;
        List<RemoteStoreChunk.Tv> old = RemoteStoreChunk.decode(legacy);
        assertEquals(1, old.size());
        assertEquals("", old.get(0).mac);
        // A garbage MAC field never becomes a wake target.
        String bad = "Bad\t192.168.1.52\t" + PIN64 + "\tzzzz";
        assertEquals("", RemoteStoreChunk.decode(bad).get(0).mac);
    }

    // ---- next-build defaults + toggle-off warning (source) -----

    @Test public void freshInstallDefaultsOffStoredWins()
            throws Exception {
        String prefs = read(
                "src/main/java/neel/nex/player/Prefs.java");
        // All three default false when unset; safeBoolean means
        // a stored choice always wins for existing users.
        assertTrue(prefs.contains(
                "safeBoolean(sp, KEY_HISTORY_ENABLED, false)"));
        assertTrue(prefs.contains(
                "safeBoolean(sp, KEY_HOME_RECENT, false)"));
        assertTrue(prefs.contains(
                "safeBoolean(sp, KEY_VIDEOS_TAB, false)"));
        // Home hides both sections cleanly when off.
        String home = read(
                "src/main/java/neel/nex/player/HomeContinueChunk.java");
        assertTrue(home.contains("if (!prefs.historyEnabled())"));
        assertTrue(home.contains("recent.isEmpty() || !enabled"));
    }

    @Test public void remoteToggleOffWarnsOnlyWithSavedTvs()
            throws Exception {
        String settings = read(
                "src/main/java/neel/nex/player/SettingsActivity.java");
        assertTrue(settings.contains("settings_remote_off_title"));
        assertTrue(settings.contains("RemoteStoreChunk.list"));
        // Cancel returns the switch to on (recreate re-reads
        // prefs, still true) and wipes nothing.
        assertTrue(settings.contains("setOnCancelListener"));
    }

    // ---- page structure (source guards) ------------------------

    @Test public void addTvButtonMatchesImportModuleStyle()
            throws Exception {
        String layout = read("src/main/res/layout/activity_remote.xml");
        int add = layout.indexOf("@+id/remoteAddTv");
        assertTrue(add >= 0);
        String btn = layout.substring(add, layout.indexOf("/>", add));
        // Same style as Modules' moduleAdd: btn_primary, 48dp,
        // bold 15sp on-accent text; bottom-right above the pill.
        assertTrue(btn.contains("@drawable/btn_primary"));
        assertTrue(btn.contains("48dp"));
        assertTrue(btn.contains("bottom|end"));
        String modules = read("src/main/res/layout/activity_modules.xml");
        assertTrue(modules.contains("@+id/moduleAdd"));
        assertTrue(modules.contains("@drawable/btn_primary"));
    }

    @Test public void remotePageShapeAndAppsPanel()
            throws Exception {
        String layout = read("src/main/res/layout/activity_remote.xml");
        for (String id : new String[]{"remoteClose", "remoteDevicePill",
                "remotePower", "remoteKeyboardBtn", "remoteDpad",
                "remoteTouchpad", "remoteBack", "remoteHome",
                "remoteApps", "remoteAppsOverlay", "remoteAppsPanel",
                "remoteAppCrunchyroll", "remoteAppYoutube",
                "remoteAppNexplayer", "remoteAppsClose",
                "remoteMute", "remoteVolDown", "remoteVolUp"}) {
            assertTrue(id, layout.contains("@+id/" + id));
        }
        // No voice/assistant control ships; the old empty slot
        // now holds the Apps button (Neel's grid icon).
        assertFalse(layout.contains("remoteVoice"));
        assertFalse(layout.contains("ic_mic"));
        assertTrue(layout.contains("@drawable/ic_remote_apps"));
        // Panel: tight + raised, cross at bottom
        // (after NexPlayer in layout order), his SVG icons,
        // stock NexPlayer icon.
        assertTrue(layout.contains("android:layout_width=\"104dp\""));
        assertTrue(layout.contains("android:layout_marginBottom=\"53dp\""));
        assertTrue(layout.indexOf("@+id/remoteAppNexplayer")
                < layout.indexOf("@+id/remoteAppsClose"));
        assertTrue(layout.contains(
                "@drawable/ic_remote_app_crunchyroll"));
        assertTrue(layout.contains("@drawable/ic_remote_app_youtube"));
        assertTrue(layout.contains("@mipmap/ic_launcher"));
        // Device pill is theme accent, never a fixed green.
        String pill = read("src/main/res/drawable/remote_pill_accent.xml");
        assertTrue(pill.contains("?attr/nexAccent"));
        assertFalse(pill.toLowerCase().contains("#2e7d32"));
        assertFalse(pill.toLowerCase().contains("green"));
        // Approved icons v2: minimal outline vectors, stroke
        // 1.9/24, low-contrast per-theme ink, header 18dp /
        // bottom 22dp glyphs, Apps keeps Neel's PNG mask.
        for (String icon : new String[]{"ic_remote_close",
                "ic_remote_power", "ic_remote_back",
                "ic_remote_home", "ic_remote_mute",
                "ic_remote_vol_down", "ic_remote_vol_up"}) {
            String v = read("src/main/res/drawable/" + icon + ".xml");
            assertTrue(icon, v.contains("strokeWidth=\"1.9\""));
            assertFalse(icon, v.contains("fillColor=\"#FF000000\""));
        }
        String home = read("src/main/res/drawable/ic_remote_home.xml");
        assertTrue(home.contains("M3.8,11 L12,3.8 L20.2,11"));
        String tint = read("src/main/res/color/remote_icon_tint.xml");
        assertTrue(tint.contains("?attr/nexRemoteInk"));
        assertTrue(tint.contains("android:alpha=\"0.38\""));
        assertTrue(layout.contains("@color/remote_icon_tint"));
        String colors = read("src/main/res/values/colors.xml");
        assertTrue(colors.contains("#7A7D82"));
        assertTrue(colors.contains("#8A7663"));
        String night = read("src/main/res/values-night/colors.xml");
        assertTrue(night.contains("#9BA0A6"));
    }

    @Test public void pairingDialogSixBoxes() throws Exception {
        String layout = read("src/main/res/layout/dialog_remote_pair.xml");
        for (int i = 0; i < 6; i++) {
            assertTrue(layout.contains("@+id/remoteCode" + i));
        }
        assertTrue(layout.contains("@string/remote_pair_title"));
        assertTrue(layout.contains("@+id/remotePairCancel"));
        assertTrue(layout.contains("@+id/remotePairConfirm"));
        String strings = read("src/main/res/values/strings_remote.xml");
        assertTrue(strings.contains("Enter the code shown on your TV"));
        // Theme surface, not a fixed dark dialog.
        String bg = read("src/main/res/drawable/remote_dialog_bg.xml");
        assertTrue(bg.contains("?attr/nexCard"));
    }

    @Test public void deviceMenuAndPillFade() throws Exception {
        String menu = read("src/main/res/layout/sheet_remote_device.xml");
        for (String id : new String[]{"remoteMenuSelect",
                "remoteMenuDisconnect", "remoteMenuSwipe",
                "remoteMenuDpad", "remoteMenuSwipeCheck",
                "remoteMenuDpadCheck"}) {
            assertTrue(id, menu.contains("@+id/" + id));
        }
        String page = read(
                "src/main/java/neel/nex/player/RemoteActivity.java");
        // Pad open/close crossfade is transform/alpha ONLY
        // (7.0.12 frame-rate fix): the pages frame is always
        // full-height with header/pill overlaying it, so no
        // animation frame changes layout height and forces a
        // full measure/layout of the tree (the 7.0.11 low
        // frame rate). No instant GONE teleport either.
        assertTrue(page.contains("ValueAnimator.ofFloat(from, 1f)"));
        assertTrue(page.contains("ValueAnimator.ofFloat(from, 0f)"));
        assertTrue(!page.contains("setHeight("));
        String frame = page.substring(
                page.indexOf("private void applyPageFrame"),
                page.indexOf("private void setPageLayers"));
        assertTrue(!frame.contains("setLayoutParams"));
        assertTrue(!frame.contains("requestLayout"));
        assertTrue(frame.contains("header.setTranslationY"));
        assertTrue(frame.contains("bottomNav.setTranslationY"));
        assertTrue(page.contains("LAYER_TYPE_HARDWARE"));
        assertTrue(page.contains("syncListChromeSpace"));
        assertTrue(page.contains("dispatchTouchEvent"));
        assertTrue(page.contains(
                "setAccessibilityTraversalBefore"));
        String layout = read(
                "src/main/res/layout/activity_remote.xml");
        assertTrue(layout.contains("<FrameLayout xmlns"));
        assertTrue(layout.contains(
                "android:layout_gravity=\"bottom\""));
        assertTrue(layout.contains("@+id/remoteListContent"));
        assertTrue(layout.contains(
                "android:clipToPadding=\"false\""));
        assertTrue(page.contains("settlePageState"));
        // Back-direction fluidity: start frame seeded before
        // visibility flips, the list rebuild runs while chrome
        // is still GONE, no nav re-attach on the close path
        // (redundant heavy rewire + async insets request), and
        // close matches open's 300ms (no 260ms rush).
        assertTrue(page.contains("applyPageFrame(from, d)"));
        String close = page.substring(
                page.indexOf("public void closeRemote()"),
                page.indexOf("private void applyPageFrame"));
        assertTrue(!close.contains("BottomNav.attach"));
        assertTrue(close.indexOf("listChunk.refresh();")
                < close.indexOf("ValueAnimator.ofFloat(from, 0f)"));
        assertTrue(page.contains("Math.round(300L * from)"));
        assertTrue(!page.contains("260L"));
        assertTrue(page.contains("settlePageState(false)"));
        assertTrue(page.contains("onBackPressed"));
        assertTrue(page.contains("KEYCODE_VOLUME_UP"));
    }

    @Test public void controllerIsRealProtocolWiring() throws Exception {
        String ui = read("src/main/java/neel/nex/player/RemoteUiChunk.java");
        assertTrue(ui.contains("new RemoteDiscoveryChunk(ctx)"));
        assertTrue(ui.contains("new RemotePairingChunk("));
        assertTrue(ui.contains("new RemoteSessionChunk("));
        assertTrue(ui.contains("RemoteIdentityChunk.savePin"));
        assertTrue(ui.contains("shutdownActive"));
        // Wrong code: SecurityException keeps the socket open
        // for a retype (protocol API), it is not a dead pairing.
        assertTrue(ui.contains("catch (SecurityException"));
        assertTrue(ui.contains("onCodeRejected"));
        // Store write refuses anything not actually sealed.
        String store = read(
                "src/main/java/neel/nex/player/RemoteStoreChunk.java");
        assertTrue(store.contains("SecretStore.isSealed(sealed)"));
        assertTrue(store.contains("isPrivateHost"));
        // Discovery only while the Add sheet is open.
        String list = read(
                "src/main/java/neel/nex/player/RemoteListChunk.java");
        assertTrue(list.contains("startDiscovery()"));
        assertTrue(list.contains("stopDiscovery()"));
        assertTrue(list.contains("LanMedia.isPrivateV4"));
    }

    @Test public void aboutLicensesMitCredit() throws Exception {
        String strings = read("src/main/res/values/strings.xml");
        assertTrue(strings.contains("about_licenses_text"));
        assertTrue(strings.contains("Pocket Remote"));
        assertTrue(strings.contains(
                "https://github.com/xway98/Ad-free-TV-remote"));
        assertTrue(strings.contains("64c004e"));
        assertTrue(strings.contains("MIT License"));
    }

    // ---- IP never shown + reference proportions ----------------

    @Test public void displayNameHidesIp() {
        assertEquals("Neel's TV",
                RemoteListChunk.displayName("Neel's TV", "192.168.1.50"));
        assertEquals("Android TV",
                RemoteListChunk.displayName("", "192.168.1.50"));
        assertEquals("Android TV",
                RemoteListChunk.displayName(null, "192.168.1.50"));
        assertEquals("Android TV", RemoteListChunk.displayName(
                "192.168.1.50", "192.168.1.50"));
        // Bare IPv4 saved as a name by older manual pairing.
        assertEquals("Android TV", RemoteListChunk.displayName(
                "10.0.0.9", "192.168.1.50"));
    }

    @Test public void noIpInListDiscoveryOrPairingUi() throws Exception {
        String row = read("src/main/res/layout/item_remote_tv.xml");
        assertFalse(row.contains("remoteTvHost"));
        String list = read(
                "src/main/java/neel/nex/player/RemoteListChunk.java");
        assertFalse(list.contains("remoteTvHost"));
        assertFalse(list.contains("tv.label()"));
        assertFalse(list.contains("showPairing(hostAddr"));
        assertTrue(list.contains("showPairing(GENERIC_NAME, hostAddr)"));
        assertTrue(list.contains("displayName(e.getValue(), hostAddr)"));
    }

    @Test public void padProportionsMatchReference() throws Exception {
        String layout = read("src/main/res/layout/activity_remote.xml");
        // D-pad fills its frame (view measures square), not fixed.
        assertFalse(layout.contains("292dp"));
        int dpad = layout.indexOf("@+id/remoteDpad");
        String dpadTag = layout.substring(dpad,
                layout.indexOf("/>", dpad));
        assertTrue(dpadTag.contains(
                "android:layout_width=\"match_parent\""));
        // Bottom row symmetrical (Neel): Back/Home/slot all
        // 80dp tall, Home 129dp wide fixed (never stretched),
        // 40dp bottom clearance above the gesture bar.
        assertTrue(layout.contains("android:layout_height=\"80dp\""));
        assertFalse(layout.contains(
                "android:layout_width=\"129dp\" android:layout_height=\"96dp\""));
        assertTrue(layout.contains("android:layout_width=\"129dp\""));
        assertTrue(layout.contains("android:layout_width=\"81dp\""));
        assertTrue(layout.contains("android:paddingBottom=\"40dp\""));
        assertFalse(layout.contains("@drawable/remote_btn92_light"));
        assertTrue(layout.contains("@drawable/remote_btn77_light"));
        assertTrue(layout.contains("@drawable/remote_btn54_light"));
        // X / power are true round 40dp circles, never a
        // squeezed stadium (Neel: round + properly scaled icon).
        assertTrue(layout.contains("@drawable/remote_circlebtn_light"));
        assertFalse(layout.contains("remote_circle_btn"));
        // Split device pill: TV icon segment + chevron segment
        // with its own end-segment shape; outlined keyboard pill.
        assertTrue(layout.contains("@drawable/ic_remote_tv"));
        assertTrue(layout.contains("@drawable/remote_pill_accent_end"));
        assertTrue(layout.contains("@drawable/remote_pill_outline"));
        // Swipe pad: nine-patch asset, no centre dot, no hint.
        String pad = read(
                "src/main/res/drawable/remote_touchpad_bg.xml");
        assertTrue(pad.contains("@drawable/remote_pad_light"));
        assertFalse(layout.contains("remoteDot"));
        assertFalse(layout.contains("remote_touchpad_hint"));
        // Theme asset sets are swapped in by background family.
        String chunk = read(
                "src/main/java/neel/nex/player/RemotePadChunk.java");
        String view = read(
                "src/main/java/neel/nex/player/RemoteDpadView.java");
        assertTrue(chunk.contains("applyRemoteAssets"));
        assertFalse(chunk.contains("remote_btn92"));
        assertTrue(chunk.contains("R.drawable.remote_btn77_dimm"));
        // Dimm ivory r-b is exactly 12: warm test must be >= 8
        // or Dimm silently loads the light set.
        assertTrue(chunk.contains("r - b >= 8"));
        assertFalse(chunk.contains("r - b > 12"));
        assertTrue(view.contains("r - b >= 8"));
        // Dark disc lifted off the page, Dimm cream/soft-coral.
        assertTrue(view.contains("0xFF232527"));
        assertTrue(view.contains("0xFF565A5F"));
        assertTrue(view.contains("0xFFE5D9CC"));
        assertTrue(view.contains("0xFFEEBBB7"));
        assertFalse(view.contains("0xFF1B1B1B"));
        assertFalse(view.contains("0xFFE4BCA7"));
        // D-pad drawing: filled centre disc, no OK text.
        assertTrue(view.contains("r * 0.39f"));
        assertFalse(view.contains("drawText"));
        assertFalse(view.contains("remote_ok"));
    }

    @Test public void appsLaunchLinksAndPivot() throws Exception {
        assertEquals("market://launch?id=com.crunchyroll.crunchyroid",
                RemoteAppsChunk.launchLink(
                        RemoteAppsChunk.PKG_CRUNCHYROLL));
        assertEquals("market://launch?id=com.google.android.youtube.tv",
                RemoteAppsChunk.launchLink(RemoteAppsChunk.PKG_YOUTUBE));
        assertEquals("market://launch?id=neel.nex.player",
                RemoteAppsChunk.launchLink(RemoteAppsChunk.PKG_NEXPLAYER));
        // Pivot fraction: inside, clamped, degenerate centred.
        assertEquals(0.5f, RemoteAppsChunk.pivotFraction(50, 0, 100),
                0.001f);
        assertEquals(0f, RemoteAppsChunk.pivotFraction(-5, 0, 100),
                0.001f);
        assertEquals(1f, RemoteAppsChunk.pivotFraction(105, 0, 100),
                0.001f);
        assertEquals(0.5f, RemoteAppsChunk.pivotFraction(5, 0, 0),
                0.001f);
        // Frame path is transform/alpha only: no layout calls
        // in applyFrame, blur pre-calculated in captureSnapshot,
        // bouncy overshoot opening.
        String chunk = read(
                "src/main/java/neel/nex/player/RemoteAppsChunk.java");
        int frame = chunk.indexOf("private void applyFrame");
        String frameBody = chunk.substring(frame,
                chunk.indexOf("private void settleOpen", frame));
        assertFalse(frameBody.contains("setLayoutParams"));
        assertFalse(frameBody.contains("requestLayout"));
        assertFalse(frameBody.contains("setPadding"));
        assertTrue(chunk.contains("captureSnapshot"));
        assertTrue(chunk.contains("OvershootInterpolator"));
        assertTrue(chunk.contains("LAYER_TYPE_HARDWARE"));
        // Frost covers EVERYTHING: snapshot filled opaque
        // with nexBg before the page draw (7.0.14 transparent
        // snapshot let sharp UI show through), blur view
        // opaque too, brand tiles restored.
        assertTrue(chunk.contains("canvas.drawColor(bg)"));
        assertTrue(chunk.contains("blur.setBackgroundColor(bg)"));
        String layout = read(
                "src/main/res/layout/activity_remote.xml");
        assertTrue(layout.contains(
                "@drawable/remote_app_tile_crunchyroll"));
        assertTrue(layout.contains(
                "@drawable/remote_app_tile_youtube"));
    }

    // ---- wake wedge / intent queue (7.5.1 area A) ------------

    @Test public void intentExpiryIsStrict() {
        assertTrue(RemoteUiChunk.intentFresh(2_000L, 1_999L));
        assertFalse(RemoteUiChunk.intentFresh(2_000L, 2_000L));
        assertFalse(RemoteUiChunk.intentFresh(0L, 1L));
    }

    @Test public void setActiveAndConfigureShapes() {
        // Proactive set_active is field 2 carrying the bits.
        java.util.List<RemotePbChunk.Field> active =
                RemotePbChunk.parse(
                        RemoteSessionChunk.setActiveMessage(0x253));
        RemotePbChunk.Field f2 = RemotePbChunk.find(active, 2);
        assertTrue(f2 != null);
        assertEquals(0x253L,
                RemotePbChunk.find(f2.sub(), 1).num);
        java.util.List<RemotePbChunk.Field> conf =
                RemotePbChunk.parse(
                        RemoteSessionChunk.configureMessage(0x253));
        RemotePbChunk.Field f1 = RemotePbChunk.find(conf, 1);
        assertTrue(f1 != null);
        assertEquals(0x253L,
                RemotePbChunk.find(f1.sub(), 1).num);
        // Split budgets: patient handshake, short TCP.
        assertTrue(RemoteSessionChunk.HANDSHAKE_TIMEOUT_MS
                > RemoteSessionChunk.TCP_TIMEOUT_MS);
    }

    @Test public void readyDeadlineAndBundledFields()
            throws Exception {
        String ui = read(
                "src/main/java/neel/nex/player/RemoteUiChunk.java");
        // Deadline armed on transport-up, clears in-flight,
        // generation-owned.
        assertTrue(ui.contains("onTransportUp"));
        assertTrue(ui.contains("armReadyDeadline(gen, tv,"));
        assertTrue(ui.contains("onConfigured"));
        assertTrue(ui.contains("READY_DEADLINE_MS"));
        assertTrue(ui.contains("cancelReadyDeadline()"));
        String session = read(
                "src/main/java/neel/nex/player/RemoteSessionChunk.java");
        // Bundled fields: no else-if chain in handle().
        int handle = session.indexOf("private void handle(");
        String body = session.substring(handle,
                session.indexOf("private static int clampVolume",
                        handle));
        assertFalse(body.contains("} else if"));
        // Proactive set_active right after configure reply.
        assertTrue(body.contains("configureMessage(active)"));
        assertTrue(body.contains("setActiveMessage(active)"));
    }

    @Test public void powerDoneAppsIntentsQueue()
            throws Exception {
        String ui = read(
                "src/main/java/neel/nex/player/RemoteUiChunk.java");
        assertTrue(ui.contains("pendingPowerUntil"));
        assertTrue(ui.contains("pendingEnterUntil"));
        assertTrue(ui.contains("pendingLaunchPkg"));
        assertTrue(ui.contains("deliverIntents(session)"));
        assertTrue(ui.contains("clearIntents()"));
        // WoL on its own thread, not behind the bg executor.
        assertTrue(ui.contains("nexplayer-tv-remote-wake"));
    }

    @Test public void manualIpAllowsEveryDot() throws Exception {
        String layout = read(
                "src/main/res/layout/dialog_remote_manual_ip.xml");
        assertTrue(layout.contains("android:inputType=\"textUri\""));
        assertFalse(layout.contains("numberDecimal"));
        String list = read(
                "src/main/java/neel/nex/player/RemoteListChunk.java");
        assertTrue(list.contains("DigitsKeyListener"));
        assertTrue(list.contains("\"0123456789.\""));
    }

    @Test public void toggleOffPageAndRepairRoute()
            throws Exception {
        String activity = read(
                "src/main/java/neel/nex/player/RemoteActivity.java");
        assertTrue(activity.contains(
                "if (!BottomNav.remoteTabShown(this))"));
        assertTrue(activity.contains("onPairAgainNeeded"));
        assertTrue(activity.contains("listChunk.beginRepair(tv)"));
        String list = read(
                "src/main/java/neel/nex/player/RemoteListChunk.java");
        assertTrue(list.contains("void beginRepair("));
        assertTrue(list.contains("remote_pair_again_menu"));
        String ui = read(
                "src/main/java/neel/nex/player/RemoteUiChunk.java");
        // Record pin authoritative, per-host one-shot fallback.
        assertTrue(ui.contains("tryPinFallback(tv)"));
        assertTrue(ui.contains("onPairAgainNeeded(tv)"));
    }

    @Test public void discoveryResolveAndCandidateGuards()
            throws Exception {
        String disc = read(
                "src/main/java/neel/nex/player/RemoteDiscoveryChunk.java");
        assertTrue(disc.contains("RESOLVE_TIMEOUT_MS"));
        assertTrue(disc.contains("lostServices"));
        assertTrue(disc.contains("seq != resolveSeq"));
        String ui = read(
                "src/main/java/neel/nex/player/RemoteUiChunk.java");
        assertTrue(ui.contains("evaluateKnownCandidates()"));
        assertTrue(ui.contains("pendingCandidates"));
        assertTrue(ui.contains("NAME_GATE_FAILURES"));
        assertTrue(ui.contains("restartDiscovery"));
    }

    @Test public void pairingCapAndPaste() throws Exception {
        String ui = read(
                "src/main/java/neel/nex/player/RemoteUiChunk.java");
        assertTrue(ui.contains("MAX_PAIR_CODE_ATTEMPTS"));
        assertTrue(ui.contains("pairCodeAttempts"));
        String list = read(
                "src/main/java/neel/nex/player/RemoteListChunk.java");
        // Strip-then-cap paste, not LengthFilter(6) truncation.
        assertFalse(list.contains("LengthFilter(6)"));
        assertTrue(list.contains("clean.substring(0, 6)"));
    }
}
