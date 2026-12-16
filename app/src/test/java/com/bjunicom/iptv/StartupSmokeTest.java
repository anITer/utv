package com.bjunicom.iptv;

import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import com.bjunicom.iptv.player.IjkVideoView;
import com.bjunicom.iptv.ui.MainActivity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;
import org.robolectric.shadows.ShadowSurfaceView;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = IptvApplication.class)
public class StartupSmokeTest {

    @org.junit.Before
    public void setUpTestIsolation() {
        android.app.Application app = org.robolectric.RuntimeEnvironment.getApplication();
        com.bjunicom.iptv.report.ChannelListShareManager.getInstance(app)
                .setListEndpointUrl("http://127.0.0.1:1/api/v1/channel-lists");
    }

    @Test
    public void testMainActivityStartupAndSurfaceCreated() {
        ShadowLog.stream = System.out;
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            activity.onWindowFocusChanged(true);

            IjkVideoView videoView = activity.findViewById(R.id.ijk_video_view);
            SurfaceView surfaceView = (SurfaceView) videoView.getChildAt(0);
            ShadowSurfaceView.FakeSurfaceHolder holder = Shadows.shadowOf(surfaceView).getFakeSurfaceHolder();
            for (SurfaceHolder.Callback cb : holder.getCallbacks()) {
                cb.surfaceCreated(holder);
                cb.surfaceChanged(holder, 1, 1920, 1080);
            }

            Robolectric.flushForegroundThreadScheduler();
        }
    }

    @Test
    public void testSinglePlayerInstanceStrategyAcrossAllCores() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            activity.onWindowFocusChanged(true);

            IjkVideoView videoView = activity.findViewById(R.id.ijk_video_view);
            assertEquals(1, IjkVideoView.PLAYER_POOL_SIZE);
            assertEquals(1, videoView.getPlayerPoolSize());
            assertNotNull(videoView.getPlayerSlots());
            assertEquals(1, videoView.getPlayerSlots().length);
            assertEquals(null, videoView.getBackgroundSlot());

            SurfaceView surfaceView = (SurfaceView) videoView.getChildAt(0);
            ShadowSurfaceView.FakeSurfaceHolder holder = Shadows.shadowOf(surfaceView).getFakeSurfaceHolder();
            for (SurfaceHolder.Callback cb : holder.getCallbacks()) {
                cb.surfaceCreated(holder);
                cb.surfaceChanged(holder, 1, 1920, 1080);
            }
            org.robolectric.shadows.ShadowLooper.runUiThreadTasks();

            com.bjunicom.iptv.config.IptvSettings settings =
                    new com.bjunicom.iptv.config.IptvSettings(activity);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV, settings.getPlayerType());

            IjkVideoView.PlayerSlot initialActive = videoView.getActiveSlot();
            assertNotNull(initialActive);
            assertNotNull(initialActive.player);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV, initialActive.playerType);
            assertTrue(initialActive.player instanceof com.bjunicom.iptv.player.UTVPlayer);
            assertNotNull(initialActive.rawChannelUrl);
            assertEquals(null, videoView.getBackgroundSlot());
            assertTrue(videoView.areOffscreenPlayersStopped());

            String initialActiveRawUrl = initialActive.rawChannelUrl;

            // Hide HUD first so DPAD_UP switches to the next channel
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));

            // Switch to next channel (DPAD_UP) -> reuses the single activeSlot without creating any background player
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));

            assertSame(initialActive, videoView.getActiveSlot());
            assertNotNull(videoView.getActiveSlot().player);
            assertFalse(initialActiveRawUrl.equals(videoView.getActiveSlot().rawChannelUrl));
            assertEquals(null, videoView.getBackgroundSlot());
            assertTrue(videoView.areOffscreenPlayersStopped());

            // Switch back to previous channel (DPAD_DOWN) -> still reuses the single activeSlot
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN));

            assertSame(initialActive, videoView.getActiveSlot());
            assertEquals(initialActiveRawUrl, videoView.getActiveSlot().rawChannelUrl);
            assertEquals(null, videoView.getBackgroundSlot());
            assertTrue(videoView.areOffscreenPlayersStopped());

            // Switch player core to AndroidMediaPlayer (PLAYER_ANDROID_MEDIA) and verify only 1 instance is used
            settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_ANDROID_MEDIA);
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));

            assertEquals(1, videoView.getPlayerSlots().length);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.PLAYER_ANDROID_MEDIA, videoView.getActiveSlot().playerType);
            assertTrue(videoView.getActiveSlot().player instanceof tv.danmaku.ijk.media.player.AndroidMediaPlayer);
            assertEquals(null, videoView.getBackgroundSlot());
            assertTrue(videoView.getDecoderName().contains("单实例"));
            // Verify when AndroidMediaPlayer finishes preparing, TsHardwareAudioCompanion is NOT started (preventing dual audio playback)
            videoView.checkAndStartHwAudioIfNeeded();
            assertFalse(videoView.isHwAudioCompanionRunning());

            // Switch player core to UTVPlayer (PLAYER_UTV) and verify only 1 UTVPlayer instance is used and reused across channel switches
            settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV);
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));

            assertEquals(1, videoView.getPlayerSlots().length);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV, videoView.getActiveSlot().playerType);
            assertTrue(videoView.getActiveSlot().player instanceof com.bjunicom.iptv.player.UTVPlayer);
            assertEquals(null, videoView.getBackgroundSlot());

            com.bjunicom.iptv.player.UTVPlayer utvPlayer = videoView.getUtvPlayer();
            assertNotNull(utvPlayer);
            assertSame(videoView.getActiveSlot().player, utvPlayer);
            assertNotNull(utvPlayer.getExoPlayer());

            // Verify TsExtractor factory returns a single TsExtractor (skipping sniff() in BundledExtractorsAdapter)
            // and filters private stream_type=0x06 while using TimestampAdjuster(0L)
            com.google.android.exoplayer2.extractor.Extractor[] extractors =
                    new com.bjunicom.iptv.player.IptvTsExtractorsFactory()
                            .createExtractors(android.net.Uri.parse("http://192.168.2.1:8012/rtp/239.3.1.129:8008"), java.util.Collections.emptyMap());
            assertEquals(1, extractors.length);
            assertTrue(extractors[0] instanceof com.google.android.exoplayer2.extractor.ts.TsExtractor);

            // Verify UTVStreamDataSource 188B TS sync alignment helper
            byte[] unalignedTs = new byte[17 + 188 * 5];
            for (int p = 0; p < 5; p++) {
                unalignedTs[17 + p * 188] = 0x47;
            }
            assertEquals(17, com.bjunicom.iptv.player.UTVStreamDataSource.findTsSyncOffset(unalignedTs, unalignedTs.length));

            // Switch to next channel on UTVPlayer -> reuses the same single UTVPlayer instance in mActiveSlot
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));
            assertSame(utvPlayer, videoView.getUtvPlayer());
            assertEquals(null, videoView.getBackgroundSlot());
            assertTrue(videoView.getDecoderName().contains("单实例"));

            // Verify AdaptiveMediaCodecVideoRenderer.canReuseCodec() returns REUSE_RESULT_YES_WITH_FLUSH across CCTV-1 -> CCTV-2
            com.bjunicom.iptv.player.UTVPlayer.AdaptiveMediaCodecVideoRenderer adaptiveRenderer =
                    new com.bjunicom.iptv.player.UTVPlayer.AdaptiveMediaCodecVideoRenderer(
                            activity,
                            com.google.android.exoplayer2.mediacodec.MediaCodecAdapter.Factory.DEFAULT,
                            com.google.android.exoplayer2.mediacodec.MediaCodecSelector.DEFAULT,
                            1500L,
                            true,
                            null,
                            null,
                            50,
                            utvPlayer);
            com.google.android.exoplayer2.Format cctv1Format = new com.google.android.exoplayer2.Format.Builder()
                    .setSampleMimeType(com.google.android.exoplayer2.util.MimeTypes.VIDEO_H264)
                    .setWidth(1920)
                    .setHeight(1080)
                    .build();
            com.google.android.exoplayer2.Format cctv2Format = new com.google.android.exoplayer2.Format.Builder()
                    .setSampleMimeType(com.google.android.exoplayer2.util.MimeTypes.VIDEO_H264)
                    .setWidth(1920)
                    .setHeight(1080)
                    .build();
            com.google.android.exoplayer2.mediacodec.MediaCodecInfo hwCodecInfo =
                    com.google.android.exoplayer2.mediacodec.MediaCodecInfo.newInstance(
                            "c2.qti.avc.decoder",
                            com.google.android.exoplayer2.util.MimeTypes.VIDEO_H264,
                            com.google.android.exoplayer2.util.MimeTypes.VIDEO_H264,
                            null,
                            true,
                            false,
                            true,
                            false,
                            false);
            com.google.android.exoplayer2.mediacodec.MediaCodecInfo swCodecInfo =
                    com.google.android.exoplayer2.mediacodec.MediaCodecInfo.newInstance(
                            "c2.android.avc.decoder",
                            com.google.android.exoplayer2.util.MimeTypes.VIDEO_H264,
                            com.google.android.exoplayer2.util.MimeTypes.VIDEO_H264,
                            null,
                            false,
                            true,
                            false,
                            false,
                            false);

            // 1. Default is hardware decoding for both IjkPlayer and ExoPlayer
            assertTrue(settings.isMediaCodecEnabled());
            assertTrue(settings.isMediaCodecHevcEnabled());
            assertTrue(com.bjunicom.iptv.player.UTVPlayer.isHardwareDecodingPreferred("video/avc", settings));
            assertTrue(com.bjunicom.iptv.player.UTVPlayer.isHardwareDecodingPreferred("video/hevc", settings));
            java.util.List<com.google.android.exoplayer2.mediacodec.MediaCodecInfo> orderedDefault =
                    com.bjunicom.iptv.player.UTVPlayer.selectDecodersForSettings(
                            java.util.Arrays.asList(swCodecInfo, hwCodecInfo), "video/avc", settings);
            assertSame(hwCodecInfo, orderedDefault.get(0));
            assertTrue(videoView.getDecoderName().contains("硬解"));

            com.bjunicom.iptv.player.PlaybackPolicyTest.initializeCodecBounds(
                    adaptiveRenderer, hwCodecInfo, cctv1Format);
            com.google.android.exoplayer2.decoder.DecoderReuseEvaluation eval =
                    adaptiveRenderer.canReuseCodec(hwCodecInfo, cctv1Format, cctv2Format);
            assertTrue(eval.result != com.google.android.exoplayer2.decoder.DecoderReuseEvaluation.REUSE_RESULT_NO);
            // Querying reuse capability does not represent an actual renderer reuse event.
            assertEquals(0, utvPlayer.getCodecReuseHitCount());

            // 2. When user switches to software decoding in settings, both ExoPlayer and IjkPlayer switch to software decoding
            settings.setMediaCodecEnabled(false);
            settings.setMediaCodecHevcEnabled(false);
            assertFalse(com.bjunicom.iptv.player.UTVPlayer.isHardwareDecodingPreferred("video/avc", settings));
            assertFalse(com.bjunicom.iptv.player.UTVPlayer.isHardwareDecodingPreferred("video/hevc", settings));
            java.util.List<com.google.android.exoplayer2.mediacodec.MediaCodecInfo> orderedSw =
                    com.bjunicom.iptv.player.UTVPlayer.selectDecodersForSettings(
                            java.util.Arrays.asList(hwCodecInfo, swCodecInfo), "video/avc", settings);
            assertSame(swCodecInfo, orderedSw.get(0));

            // Hardware decoder is rejected when software decoding is requested
            com.google.android.exoplayer2.decoder.DecoderReuseEvaluation rejectHwEval =
                    adaptiveRenderer.canReuseCodec(hwCodecInfo, cctv1Format, cctv2Format);
            assertEquals(com.google.android.exoplayer2.decoder.DecoderReuseEvaluation.REUSE_RESULT_NO, rejectHwEval.result);
            assertEquals(com.google.android.exoplayer2.decoder.DecoderReuseEvaluation.DISCARD_REASON_APP_OVERRIDE,
                    rejectHwEval.discardReasons);
            assertTrue(videoView.getDecoderName().contains("软解"));

            // Changing the preference alone does not change the currently running backend.
            settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_IJK);
            assertTrue(videoView.getDecoderName().contains("ExoPlayer"));

            // Restore default hardware decoding & switch back to PLAYER_UTV to test PlaceholderSurface & idle stop
            settings.setMediaCodecEnabled(true);
            settings.setMediaCodecHevcEnabled(true);
            settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV);
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));
            utvPlayer = videoView.getUtvPlayer();
            assertNotNull(utvPlayer);

            // Verify PlaceholderSurface parking when external UI SurfaceView is destroyed
            for (SurfaceHolder.Callback cb : holder.getCallbacks()) {
                cb.surfaceDestroyed(holder);
            }
            assertTrue(utvPlayer.isAttachedToPlaceholderSurface());
            assertTrue(videoView.areOffscreenPlayersStopped());
            assertEquals(null, videoView.getBackgroundSlot());

            // Verify player settings dialog has the three options: IjkPlayer, ExoPlayer, MediaPlayer
            android.view.View settingsView = android.view.LayoutInflater.from(activity)
                    .inflate(R.layout.dialog_player_settings, null);
            android.widget.RadioButton rbIjk = settingsView.findViewById(R.id.rb_core_ijk);
            android.widget.RadioButton rbExo = settingsView.findViewById(R.id.rb_core_utv);
            android.widget.RadioButton rbMedia = settingsView.findViewById(R.id.rb_core_android);
            assertEquals("IjkPlayer", rbIjk.getText().toString());
            assertEquals("ExoPlayer", rbExo.getText().toString());
            assertEquals("MediaPlayer", rbMedia.getText().toString());

            // Restore default PLAYER_UTV
            settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV);
        }
    }

    @Test
    public void testSwitchFromIjkToMediaPlayerPreservesRenderViewAndSurface() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            IjkVideoView videoView = activity.findViewById(R.id.ijk_video_view);
            SurfaceView initialSurfaceView = (SurfaceView) videoView.getChildAt(0);
            ShadowSurfaceView.FakeSurfaceHolder holder = Shadows.shadowOf(initialSurfaceView).getFakeSurfaceHolder();
            for (SurfaceHolder.Callback cb : holder.getCallbacks()) {
                cb.surfaceCreated(holder);
                cb.surfaceChanged(holder, 1, 1920, 1080);
            }

            // Calling setRender with the same render type should not recreate the SurfaceView
            videoView.setRender(IjkVideoView.RENDER_SURFACE_VIEW);
            assertSame(initialSurfaceView, videoView.getChildAt(0));

            // Switching to TextureView and back should clear stale surface holder and recreate cleanly
            videoView.setRender(IjkVideoView.RENDER_TEXTURE_VIEW);
            assertFalse(videoView.getChildAt(0) instanceof SurfaceView);
            videoView.setRender(IjkVideoView.RENDER_SURFACE_VIEW);
            assertTrue(videoView.getChildAt(0) instanceof SurfaceView);
        }
    }

    @Test
    public void testPlaybackLeftRightKeyMovesHudButtonFocus() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            activity.onWindowFocusChanged(true);

            int[] expectedOrder = {
                    R.id.btn_toggle_drawer,
                    R.id.btn_switch_isp,
                    R.id.btn_upload_m3u,
                    R.id.btn_open_scanner,
                    R.id.btn_open_settings,
                    R.id.btn_prev_channel,
                    R.id.btn_next_channel,
                    R.id.btn_numpad_dialog,
                    R.id.btn_favorite_channel,
                    R.id.btn_aspect_ratio,
                    R.id.btn_reload_stream
            };

            // Initial HUD focus is on the first HUD button
            assertNotNull(activity.getFocusedHudButton());
            assertEquals(expectedOrder[0], activity.getFocusedHudButton().getId());
            assertTrue(activity.getFocusedHudButton().isSelected());

            // Pressing DPAD_RIGHT steps through all HUD buttons and wraps around
            for (int i = 1; i <= expectedOrder.length; i++) {
                activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
                activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
                int expectedId = expectedOrder[i % expectedOrder.length];
                assertEquals(expectedId, activity.getFocusedHudButton().getId());
                assertTrue(activity.getFocusedHudButton().isSelected());
                assertTrue(activity.getFocusedHudButton().getScaleX() > 1.0f);
            }

            // Pressing DPAD_LEFT moves focus backwards
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT));
            assertEquals(R.id.btn_reload_stream, activity.getFocusedHudButton().getId());
            assertTrue(activity.getFocusedHudButton().isSelected());

            // Hide HUD via BACK key -> both HUD and drawer should be GONE
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.player_hud_overlay).getVisibility());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.channel_drawer_panel).getVisibility());

            // In full-screen playback (both GONE), pressing OK brings up the info page (HUD), NOT channel drawer
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
            assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.player_hud_overlay).getVisibility());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.channel_drawer_panel).getVisibility());

            // Hide HUD again via BACK key
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.player_hud_overlay).getVisibility());

            // In full-screen playback (both GONE), pressing DPAD_LEFT brings up channel drawer, NOT HUD
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT));
            assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.channel_drawer_panel).getVisibility());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.player_hud_overlay).getVisibility());

            // Close channel drawer via BACK key -> both GONE (does not pop up HUD)
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.channel_drawer_panel).getVisibility());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.player_hud_overlay).getVisibility());

            // In full-screen playback (both GONE), pressing DPAD_RIGHT also brings up channel drawer, NOT HUD
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
            assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.channel_drawer_panel).getVisibility());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.player_hud_overlay).getVisibility());
        }
    }

    @Test
    public void testChannelDrawerCyclicCategoryNavigationAndAutoHide() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            activity.onWindowFocusChanged(true);

            // Click the toggle drawer button to open the channel list drawer (and hide HUD so they are not shown together)
            activity.findViewById(R.id.btn_toggle_drawer).performClick();
            assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.channel_drawer_panel).getVisibility());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.player_hud_overlay).getVisibility());

            androidx.recyclerview.widget.RecyclerView rvCategories = activity.findViewById(R.id.rv_categories);
            rvCategories.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(420, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(48, android.view.View.MeasureSpec.EXACTLY));
            rvCategories.layout(0, 0, 420, 48);
            com.bjunicom.iptv.ui.adapter.CategoryAdapter adapter =
                    (com.bjunicom.iptv.ui.adapter.CategoryAdapter) rvCategories.getAdapter();
            assertNotNull(adapter);
            int totalCategories = adapter.getItemCount();
            assertTrue(totalCategories > 2);
            assertEquals(0, adapter.getSelectedPosition());

            // Continuously press DPAD_RIGHT across all categories (including empty Favorites) and wrap around twice
            for (int step = 1; step <= totalCategories * 2; step++) {
                activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
                activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
                org.robolectric.shadows.ShadowLooper.runUiThreadTasks();
                int expectedPos = step % totalCategories;
                assertEquals(expectedPos, adapter.getSelectedPosition());
                // Focus must never drift to the top search EditText when switching to an empty category
                assertFalse(activity.findViewById(R.id.et_search_channel).hasFocus());
                androidx.recyclerview.widget.RecyclerView.ViewHolder vh =
                        rvCategories.findViewHolderForAdapterPosition(expectedPos);
                if (vh != null && vh.itemView != null) {
                    assertTrue(vh.itemView.findViewById(R.id.tv_category_name).isSelected());
                }
            }

            // Continuously press DPAD_LEFT across all categories and wrap around backwards twice
            for (int step = 1; step <= totalCategories * 2; step++) {
                activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT));
                activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT));
                org.robolectric.shadows.ShadowLooper.runUiThreadTasks();
                int expected = ((totalCategories * 2 - step) % totalCategories + totalCategories) % totalCategories;
                assertEquals(expected, adapter.getSelectedPosition());
                assertFalse(activity.findViewById(R.id.et_search_channel).hasFocus());
            }

            // Advance main looper by 6000ms (HUD_AUTO_HIDE_MS) and verify both channel drawer and HUD auto-hide
            org.robolectric.shadows.ShadowLooper.idleMainLooper(6000, java.util.concurrent.TimeUnit.MILLISECONDS);
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.channel_drawer_panel).getVisibility());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.player_hud_overlay).getVisibility());
        }
    }

    @Test
    public void testSwitchIspBetweenUnicomMobileAndTelecom() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            com.bjunicom.iptv.repository.ChannelRepository repo =
                    com.bjunicom.iptv.repository.ChannelRepository.getInstance(activity);
            com.bjunicom.iptv.config.IptvSettings settings =
                    new com.bjunicom.iptv.config.IptvSettings(activity);

            // 1. Default is Beijing Unicom
            activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_UNICOM);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_UNICOM, settings.getIspProvider());
            assertTrue(repo.getAllChannels().size() >= 100);
            assertTrue(repo.getAllChannels().get(0).getRawUrl().startsWith("rtp://239.3.1."));

            // 2. Switch to Beijing Mobile IPTV
            activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_MOBILE);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_MOBILE, settings.getIspProvider());
            assertTrue(repo.getAllChannels().size() >= 25);
            assertTrue(repo.getAllChannels().get(0).isHlsStream());
            assertTrue(repo.getCategoryGroups().contains(com.bjunicom.iptv.repository.ChannelRepository.GROUP_HD_NEWTV));

            // 3. Switch to Beijing Telecom IPTV
            activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_TELECOM);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_TELECOM, settings.getIspProvider());
            assertEquals(176, repo.getAllChannels().size());
            assertTrue(repo.getAllChannels().get(0).getRawUrl().startsWith("rtp://225.1.8."));
            assertFalse(repo.filterChannels(com.bjunicom.iptv.repository.ChannelRepository.GROUP_HD_CCTV, "", false).isEmpty());
            assertFalse(repo.filterChannels(com.bjunicom.iptv.repository.ChannelRepository.GROUP_HD_SATELLITE, "", false).isEmpty());
            assertFalse(repo.filterChannels(com.bjunicom.iptv.repository.ChannelRepository.GROUP_HD_BJ, "", false).isEmpty());
            assertFalse(repo.filterChannels(com.bjunicom.iptv.repository.ChannelRepository.GROUP_4K, "", false).isEmpty());
            assertEquals("225.1.8", settings.getScanSubnet());

            // 4. Switch to All Merged (Unicom + Mobile + Telecom)
            activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_ALL_MERGED);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_ALL_MERGED, settings.getIspProvider());
            assertTrue(repo.getAllChannels().size() > 350);
            assertTrue(repo.getCategoryGroups().contains(com.bjunicom.iptv.repository.ChannelRepository.GROUP_ISP_MOBILE));
            assertTrue(repo.getCategoryGroups().contains(com.bjunicom.iptv.repository.ChannelRepository.GROUP_ISP_TELECOM));

            // Restore Unicom
            activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_UNICOM);
            assertEquals("239.3.1", settings.getScanSubnet());
            Robolectric.flushForegroundThreadScheduler();
        }
    }

    @Test
    public void testUploadAndApplyCustomM3uPlaylist() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            com.bjunicom.iptv.repository.ChannelRepository repo =
                    com.bjunicom.iptv.repository.ChannelRepository.getInstance(activity);
            com.bjunicom.iptv.config.IptvSettings settings =
                    new com.bjunicom.iptv.config.IptvSettings(activity);

            String customM3u = "#EXTM3U\n" +
                    "#EXTINF:-1 tvg-id=\"1\" tvg-name=\"CCTV1\" group-title=\"自选央视频道\",CCTV-1综合[1][高清]\n" +
                    "rtp://239.3.1.129:8008\n" +
                    "#EXTINF:-1 tvg-id=\"85\" tvg-name=\"CCTV4K\" group-title=\"自选4K专区;4K\",CCTV-4K超高清[85][4K]\n" +
                    "rtp://239.3.1.244:2000\n";

            com.bjunicom.iptv.parser.M3uParser.M3uInspectionReport report =
                    repo.importCustomM3uContent(customM3u, "user_iptv.m3u", true);
            assertTrue(report.isValid());
            assertEquals(2, report.validChannelCount);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_CUSTOM_M3U, settings.getIspProvider());
            assertEquals("user_iptv.m3u", settings.getCustomM3uName());
            assertTrue(repo.hasCustomUploadedM3u());
            assertEquals(2, repo.getAllChannels().size());
            assertTrue(repo.getCategoryGroups().contains("自选央视频道"));
            assertTrue(repo.getCategoryGroups().contains("自选4K专区"));

            // Switch to custom ISP mode via MainActivity and verify it stays in custom ISP mode
            activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_CUSTOM_M3U);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_CUSTOM_M3U, settings.getIspProvider());

            // Restore Unicom
            activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_UNICOM);
            assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_UNICOM, settings.getIspProvider());
            Robolectric.flushForegroundThreadScheduler();
        }
    }

    @Test
    public void testAppUpdateManagerVersionComparisonAndReleaseParsing() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().get();
            assertEquals("1.4.0", com.bjunicom.iptv.update.AppUpdateManager.getCurrentVersionName(activity));
        }
        assertEquals("1.4.0", com.bjunicom.iptv.update.AppUpdateManager.CURRENT_VERSION_NAME);
        assertTrue(com.bjunicom.iptv.update.AppUpdateManager.isNewerVersion("v1.5.0", "1.4.0"));
        assertTrue(com.bjunicom.iptv.update.AppUpdateManager.isNewerVersion("1.4.1", "1.4.0"));
        assertTrue(com.bjunicom.iptv.update.AppUpdateManager.isNewerVersion("2.0", "1.9.9"));
        assertFalse(com.bjunicom.iptv.update.AppUpdateManager.isNewerVersion("1.4.0", "1.4.0"));
        assertFalse(com.bjunicom.iptv.update.AppUpdateManager.isNewerVersion("v1.3.1", "1.4.0"));

        String sampleApiJson = "[\n" +
                "  {\n" +
                "    \"tag_name\": \"v1.2.0\",\n" +
                "    \"name\": \"uTV v1.2.0 Release\",\n" +
                "    \"draft\": false,\n" +
                "    \"body\": \"Fix playback and add update checker\",\n" +
                "    \"assets\": [\n" +
                "      {\n" +
                "        \"name\": \"utv-v1.2.0-release.apk\",\n" +
                "        \"size\": 13109007,\n" +
                "        \"browser_download_url\": \"https://github.com/anITer/utv/releases/download/v1.2.0/utv-v1.2.0-release.apk\"\n" +
                "      }\n" +
                "    ]\n" +
                "  }\n" +
                "]";
        com.bjunicom.iptv.update.AppUpdateManager.ReleaseInfo apiInfo =
                com.bjunicom.iptv.update.AppUpdateManager.parseReleasesApiJson(sampleApiJson);
        assertNotNull(apiInfo);
        assertEquals("1.2.0", apiInfo.versionName);
        assertEquals("utv-v1.2.0-release.apk", apiInfo.apkFileName);
        assertEquals("https://github.com/anITer/utv/releases/download/v1.2.0/utv-v1.2.0-release.apk", apiInfo.apkDownloadUrl);

        String sampleHtml = "<a href=\"/anITer/utv/releases/download/v1.3.0/bj-unicom-iptv-release-signed.apk\">Download APK</a>";
        com.bjunicom.iptv.update.AppUpdateManager.ReleaseInfo htmlInfo =
                com.bjunicom.iptv.update.AppUpdateManager.parseReleasesHtml(sampleHtml);
        assertNotNull(htmlInfo);
        assertEquals("1.3.0", htmlInfo.versionName);
        assertEquals("https://github.com/anITer/utv/releases/download/v1.3.0/bj-unicom-iptv-release-signed.apk", htmlInfo.apkDownloadUrl);
    }

    @Test
    public void testMp2AudioSoftwareFallbackDecoderAndRenderer() throws Exception {
        // 1. Construct a valid MPEG-1 Layer II (MP2) 192kbps 48kHz Stereo frame (576 bytes):
        // Sync=0xFFF, ID=1(MPEG-1), Layer=10(Layer II), Protection=1(no CRC),
        // BitrateIdx=10(192kbps), SampleRateIdx=1(48000Hz), Padding=0, Mode=00(Stereo) -> 0xFFFDa400
        int headerInt = 0xFFFDA400;
        com.bjunicom.iptv.player.Mp2SoftwareDecoder.FrameHeader hdr =
                com.bjunicom.iptv.player.Mp2SoftwareDecoder.parseHeader(headerInt);
        assertNotNull(hdr);
        assertEquals(2, hdr.layer);
        assertFalse(hdr.lsf);
        assertEquals(48000, hdr.sampleRate);
        assertEquals(192, hdr.bitrateKbps);
        assertEquals(2, hdr.channels);
        assertEquals(576, hdr.frameSize);

        byte[] mp2Frame = new byte[576];
        mp2Frame[0] = (byte) 0xFF;
        mp2Frame[1] = (byte) 0xFD;
        mp2Frame[2] = (byte) 0xA4;
        mp2Frame[3] = (byte) 0x00;
        // Set subband 0 left/right bit allocation index = 1 (stepIdx=2 -> 3 bits/sample) and non-zero samples
        mp2Frame[4] = (byte) 0x11;
        for (int i = 16; i < 120; i++) {
            mp2Frame[i] = (byte) 0x5A;
        }

        com.bjunicom.iptv.player.Mp2SoftwareDecoder.Mp2Decoder decoder =
                new com.bjunicom.iptv.player.Mp2SoftwareDecoder.Mp2Decoder();
        byte[] pcm = decoder.decodeStreamChunk(mp2Frame, 0, mp2Frame.length);
        assertNotNull(pcm);
        // 1152 samples * 2 channels * 2 bytes (16-bit PCM) = 4608 bytes
        assertEquals(1152 * 2 * 2, pcm.length);
        assertEquals(48000, decoder.getSampleRate());
        assertEquals(2, decoder.getChannelCount());

        // 2. Verify UTVPlayer registers Mp2DecoderAudioRenderer and supports audio/mpeg-L2
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().get();
            com.bjunicom.iptv.player.UTVPlayer sampleUtv =
                    new com.bjunicom.iptv.player.UTVPlayer(activity);
            com.bjunicom.iptv.player.UTVPlayer.UTVRenderersFactory rf =
                    new com.bjunicom.iptv.player.UTVPlayer.UTVRenderersFactory(activity, sampleUtv);
            com.google.android.exoplayer2.Renderer[] renderers = rf.createRenderers(
                    new android.os.Handler(android.os.Looper.getMainLooper()),
                    new com.google.android.exoplayer2.video.VideoRendererEventListener() {},
                    new com.google.android.exoplayer2.audio.AudioRendererEventListener() {},
                    cues -> {},
                    metadata -> {});
            com.bjunicom.iptv.player.UTVPlayer.Mp2DecoderAudioRenderer mp2Renderer = null;
            for (com.google.android.exoplayer2.Renderer r : renderers) {
                if (r instanceof com.bjunicom.iptv.player.UTVPlayer.Mp2DecoderAudioRenderer) {
                    mp2Renderer = (com.bjunicom.iptv.player.UTVPlayer.Mp2DecoderAudioRenderer) r;
                    break;
                }
            }
            assertNotNull(mp2Renderer);
            com.google.android.exoplayer2.Format mp2Format = new com.google.android.exoplayer2.Format.Builder()
                    .setSampleMimeType(com.google.android.exoplayer2.util.MimeTypes.AUDIO_MPEG_L2)
                    .setSampleRate(48000)
                    .setChannelCount(2)
                    .build();
            int support = mp2Renderer.supportsFormat(mp2Format);
            assertEquals(com.google.android.exoplayer2.C.FORMAT_HANDLED,
                    com.google.android.exoplayer2.RendererCapabilities.getFormatSupport(support));
            sampleUtv.releasePlayer();

            // 3. Verify switching from UTVPlayer (ExoPlayer) to IjkPlayer or MediaPlayer stops ExoPlayer audio
            IjkVideoView videoView = activity.findViewById(R.id.ijk_video_view);
            com.bjunicom.iptv.config.IptvSettings settings = new com.bjunicom.iptv.config.IptvSettings(activity);
            settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV);
            videoView.setRawChannelUrl("rtp://239.3.1.129:8008");
            videoView.setVideoPath("http://127.0.0.1:18080/rtp/239.3.1.129:8008");
            com.bjunicom.iptv.player.UTVPlayer activeUtvPlayer = videoView.getUtvPlayer();
            assertNotNull(activeUtvPlayer);
            assertTrue(activeUtvPlayer.getExoPlayer().getPlayWhenReady());

            // Switch player core to PLAYER_IJK -> UTVPlayer slot must stop and mute immediately
            settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_IJK);
            videoView.setVideoPath("http://127.0.0.1:18080/rtp/239.3.1.129:8008");
            assertFalse(activeUtvPlayer.getExoPlayer().getPlayWhenReady());
            assertEquals(com.google.android.exoplayer2.Player.STATE_IDLE,
                    activeUtvPlayer.getExoPlayer().getPlaybackState());
            assertEquals(0f, activeUtvPlayer.getExoPlayer().getVolume(), 0.001f);
        }
    }

    @Test
    public void testScanCompletedSaveToLocalAndApplyReplacesDefaultAndRefreshesList() throws Exception {
        try (ActivityController<MainActivity> mainCtrl = Robolectric.buildActivity(MainActivity.class);
             ActivityController<com.bjunicom.iptv.ui.ScannerActivity> scanCtrl =
                     Robolectric.buildActivity(com.bjunicom.iptv.ui.ScannerActivity.class)) {
            MainActivity mainActivity = mainCtrl.create().start().resume().visible().get();
            com.bjunicom.iptv.ui.ScannerActivity scannerActivity = scanCtrl.create().start().resume().visible().get();

            com.bjunicom.iptv.repository.ChannelRepository repo =
                    com.bjunicom.iptv.repository.ChannelRepository.getInstance(mainActivity);
            repo.clearAppliedDefaultM3u();
            int initialDefaultCount = repo.getAllChannels().size();
            assertTrue(initialDefaultCount > 50);

            // Prepare 2 scanned channels (1 connected=true [CCTV-4K], 1 connected=false)
            com.bjunicom.iptv.model.IptvChannel ch1 = com.bjunicom.iptv.parser.M3uParser.buildChannel(
                    1,
                    "#EXTINF:-1 tvg-id=\"85\" tvg-name=\"CCTV4K\" group-title=\"[高清]央视;4K\",CCTV-4K超高清[85][4K]",
                    "rtp://239.3.1.244:2000");
            ch1.setConnected(true);
            ch1.setActualResolutionFlag("4K");
            ch1.setVideoTrackInfo("#1 hevc, 3840x2160,50fps");

            com.bjunicom.iptv.model.IptvChannel ch2 = com.bjunicom.iptv.parser.M3uParser.buildChannel(
                    2,
                    "#EXTINF:-1 tvg-id=\"2\" tvg-name=\"CCTV2\" group-title=\"[高清]央视\",CCTV-2财经[2][高清]",
                    "rtp://239.3.1.130:8008");
            ch2.setConnected(false);

            java.util.List<com.bjunicom.iptv.model.IptvChannel> scannedList =
                    java.util.Arrays.asList(ch1, ch2);
            com.bjunicom.iptv.scanner.ScanStatistics stats = new com.bjunicom.iptv.scanner.ScanStatistics();
            stats.totalChannels = 2;
            stats.connectTrueCount = 1;
            stats.connectFalseCount = 1;

            // 1. Trigger scan completion -> verify dialog with "立即应用" and "保存到本地" is shown,
            // and default channel list is NOT replaced before user chooses "立即应用"
            scannerActivity.handleScanCompleted(scannedList, stats);
            androidx.appcompat.app.AlertDialog dialog = scannerActivity.getLastCompletionDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            assertEquals("立即应用", dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).getText().toString());
            assertEquals("保存到本地", dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).getText().toString());
            assertEquals(initialDefaultCount, repo.getAllChannels().size());

            // 2. Click "保存到本地" -> verify local .m3u file is saved with only the valid connected channel,
            // and default channel list is still untouched
            java.io.File savedFile = scannerActivity.saveScanResultsToLocalM3u(scannedList);
            assertNotNull(savedFile);
            assertTrue(savedFile.exists());
            assertTrue(savedFile.length() > 0);
            assertEquals(initialDefaultCount, repo.getAllChannels().size());

            // 3. Click "立即应用" -> verify it first saves to a local .m3u file, imports that local .m3u file
            // to update the channel list, and immediately jumps MainActivity to play the first channel
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick();
            org.robolectric.shadows.ShadowLooper.runUiThreadTasks();

            assertNotNull(repo.getLastSavedLocalM3uFile());
            assertTrue(repo.getLastSavedLocalM3uFile().exists());
            assertTrue(repo.hasCustomUploadedM3u());
            assertEquals(1, repo.getAllChannels().size());
            assertEquals("rtp://239.3.1.244:2000", repo.getAllChannels().get(0).getRawUrl());

            androidx.recyclerview.widget.RecyclerView rvChannels = mainActivity.findViewById(R.id.rv_channels);
            com.bjunicom.iptv.ui.adapter.ChannelAdapter channelAdapter =
                    (com.bjunicom.iptv.ui.adapter.ChannelAdapter) rvChannels.getAdapter();
            assertNotNull(channelAdapter);
            assertEquals(1, channelAdapter.getItemCount());
            assertNotNull(mainActivity.getCurrentChannel());
            assertEquals("rtp://239.3.1.244:2000", mainActivity.getCurrentChannel().getRawUrl());

            // Clean up applied default M3U for subsequent tests
            repo.clearAppliedDefaultM3u();
            org.robolectric.shadows.ShadowLooper.runUiThreadTasks();
            assertEquals(initialDefaultCount, repo.getAllChannels().size());
        }
    }

    @Test
    public void testScanDeviceM3uFilesSupportsSystemDownloadAndExternalUsbDirs() throws Exception {
        // 1. Verify /proc/mounts USB mount point parser and volume root extraction
        java.util.List<String> procMountsSample = java.util.Arrays.asList(
                "/dev/fuse /storage/emulated rw,nosuid,nodev,noexec 0 0",
                "/dev/block/vold/public:8,1 /mnt/media_rw/1A2B-3C4D vfat rw,dirsync,nosuid,nodev 0 0",
                "/dev/fuse /storage/1A2B-3C4D fuse rw,nosuid,nodev,noexec,noatime 0 0",
                "/dev/block/sda1 /mnt/usb/sda1 exfat rw,nosuid,nodev 0 0",
                "/dev/block/sdb1 /mnt/usb_storage/USB_DISK0 ntfs rw,nosuid,nodev 0 0"
        );
        java.util.List<String> usbMounts =
                com.bjunicom.iptv.ui.CustomM3uDialogHelper.parseUsbMountPointsFromProcMounts(procMountsSample);
        assertEquals(4, usbMounts.size());
        assertTrue(usbMounts.contains("/mnt/media_rw/1A2B-3C4D"));
        assertTrue(usbMounts.contains("/storage/1A2B-3C4D"));
        assertTrue(usbMounts.contains("/mnt/usb/sda1"));
        assertTrue(usbMounts.contains("/mnt/usb_storage/USB_DISK0"));
        assertFalse(usbMounts.contains("/storage/emulated"));

        java.io.File appUsbDir = new java.io.File("/storage/1A2B-3C4D/Android/data/com.bjunicom.iptv/files");
        java.io.File extractedRoot =
                com.bjunicom.iptv.ui.CustomM3uDialogHelper.extractVolumeRootFromAppExternalDir(appUsbDir);
        assertNotNull(extractedRoot);
        assertEquals("/storage/1A2B-3C4D", extractedRoot.getAbsolutePath());

        // 2. Verify scanning both System Download directory and External USB Drive directory
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();

            java.io.File sysDownloadDir = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            sysDownloadDir.mkdirs();
            java.io.File downloadM3u = new java.io.File(sysDownloadDir, "system_download_iptv.m3u");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(downloadM3u)) {
                fos.write(("#EXTM3U\n#EXTINF:-1,CCTV-1\nrtp://239.3.1.129:8008\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }

            java.io.File simulatedUsbRoot = new java.io.File(activity.getCacheDir(), "simulated_usb_drive_1A2B");
            java.io.File usbSubFolder = new java.io.File(simulatedUsbRoot, "iptv_playlists");
            usbSubFolder.mkdirs();
            java.io.File usbRootM3u = new java.io.File(simulatedUsbRoot, "usb_root_channels.m3u");
            java.io.File usbSubM3u = new java.io.File(usbSubFolder, "usb_sub_channels.m3u8");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(usbRootM3u)) {
                fos.write(("#EXTM3U\n#EXTINF:-1,CCTV-2\nrtp://239.3.1.130:8008\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(usbSubM3u)) {
                fos.write(("#EXTM3U\n#EXTINF:-1,CCTV-4K\nrtp://239.3.1.244:2000\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }

            com.bjunicom.iptv.ui.CustomM3uDialogHelper.clearCustomUsbScanRoots();
            com.bjunicom.iptv.ui.CustomM3uDialogHelper.addCustomUsbScanRoot(simulatedUsbRoot);
            try {
                com.bjunicom.iptv.ui.CustomM3uDialogHelper helper =
                        new com.bjunicom.iptv.ui.CustomM3uDialogHelper(activity, null);
                java.util.List<java.io.File> found = helper.scanDeviceM3uFiles();
                assertTrue(found.contains(usbRootM3u));
                assertTrue(found.contains(usbSubM3u));
                assertTrue(found.contains(downloadM3u));

                java.util.List<java.io.File> usbDirs =
                        com.bjunicom.iptv.ui.CustomM3uDialogHelper.collectExternalUsbDirectories(activity);
                java.util.List<java.io.File> downloadDirs =
                        com.bjunicom.iptv.ui.CustomM3uDialogHelper.collectSystemDownloadDirectories(activity);
                assertEquals("[外接U盘]", com.bjunicom.iptv.ui.CustomM3uDialogHelper
                        .formatScannedFileSourceTag(usbRootM3u, usbDirs, downloadDirs));
                assertEquals("[外接U盘]", com.bjunicom.iptv.ui.CustomM3uDialogHelper
                        .formatScannedFileSourceTag(usbSubM3u, usbDirs, downloadDirs));
                assertEquals("[系统Download]", com.bjunicom.iptv.ui.CustomM3uDialogHelper
                        .formatScannedFileSourceTag(downloadM3u, usbDirs, downloadDirs));

                helper.showLocalM3uFilesPickerDialog();
                assertNotNull(helper.getLastLocalFilesDialog());
                assertTrue(helper.getLastLocalFilesDialog().isShowing());
                helper.getLastLocalFilesDialog().dismiss();

                // 3. Verify M3U content preview window disables scrollbar by default when selected/focused,
                // and only enables scrollbar after becoming focused and pressing OK key again
                helper.showUploadAndInspectDialog();
                org.robolectric.shadows.ShadowLooper.runUiThreadTasks();
                android.widget.EditText etContent = helper.getContentPreviewView();
                assertNotNull(etContent);
                assertFalse(etContent.isVerticalScrollBarEnabled());
                assertFalse(helper.isContentPreviewScrollBarEnabled());

                // Move focus to the content preview window -> scrollbar remains disabled by default
                etContent.requestFocus();
                assertTrue(etContent.hasFocus());
                assertFalse(etContent.isVerticalScrollBarEnabled());
                assertFalse(helper.isContentPreviewScrollBarEnabled());

                // Pressing DPAD_DOWN while scrollbar is disabled navigates focus down to btn_inspect_m3u_content
                etContent.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
                etContent.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN));
                assertFalse(etContent.hasFocus());

                // Focus content preview window again and press OK (KEYCODE_DPAD_CENTER) -> scrollbar is now enabled
                etContent.requestFocus();
                assertTrue(etContent.hasFocus());
                assertFalse(helper.isContentPreviewScrollBarEnabled());
                etContent.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
                etContent.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
                assertTrue(etContent.isVerticalScrollBarEnabled());
                assertTrue(helper.isContentPreviewScrollBarEnabled());

                // Pressing BACK while scrollbar is enabled exits scrollbar mode back to normal focus mode
                etContent.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
                etContent.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
                assertFalse(etContent.isVerticalScrollBarEnabled());
                assertFalse(helper.isContentPreviewScrollBarEnabled());
            } finally {
                com.bjunicom.iptv.ui.CustomM3uDialogHelper.clearCustomUsbScanRoots();
                downloadM3u.delete();
                usbSubM3u.delete();
                usbRootM3u.delete();
                usbSubFolder.delete();
                simulatedUsbRoot.delete();
            }
        }
    }

    @Test
    public void testDeviceProfileReportPayloadAndIdempotentRetryCallbacks() throws Exception {
        // 1. Verify URL normalization and report_id format
        assertEquals("http://104.223.42.150:8080/api/v1/report",
                com.bjunicom.iptv.report.DataReportManager.REPORT_API_URL);
        assertEquals("http://104.223.42.150:8080/api/v1/report",
                com.bjunicom.iptv.report.DataReportManager.normalizeReportUrl(
                        "http://http://104.223.42.150/api/v1/report"));
        assertEquals("http://104.223.42.150:8080/api/v1/report",
                com.bjunicom.iptv.report.DataReportManager.normalizeReportUrl(
                        "http://http://104.223.42.150:8080/api/v1/report"));
        String generatedReportId = com.bjunicom.iptv.report.DataReportManager.generateReportId();
        assertTrue(generatedReportId.matches("^req_[0-9a-f]{10}$"));
        assertEquals("11.0", com.bjunicom.iptv.report.DataReportManager.formatOsVersion("11"));
        assertEquals("Mozilla/5.0 (Linux; U; Android 11; MiBox4 Build/RQ3A.211001.001)",
                com.bjunicom.iptv.report.DataReportManager.buildUserAgent("11", "MiBox4", "RQ3A.211001.001"));

        // 2. Verify exact JSON payload structure matching specification sample
        com.bjunicom.iptv.report.DataReportManager.DeviceProfile sampleDevice =
                new com.bjunicom.iptv.report.DataReportManager.DeviceProfile(
                        "d4e5f6a7-b8c9-40d1-a2b3-c4d5e6f7a8b9",
                        "Android",
                        "Xiaomi",
                        "MiBox4",
                        "11.0",
                        1920,
                        1080,
                        2.0,
                        4096,
                        16384,
                        false,
                        "ExoPlayer",
                        true
                );
        com.bjunicom.iptv.report.DataReportManager.EnvProfile sampleEnv =
                new com.bjunicom.iptv.report.DataReportManager.EnvProfile(
                        "1.0.0",
                        "102",
                        "landing_page_a",
                        "Ethernet",
                        "China Telecom",
                        "zh-CN",
                        "Asia/Shanghai",
                        "Mozilla/5.0 (Linux; U; Android 11; MiBox4 Build/RQ3A.211001.001)"
                );
        com.bjunicom.iptv.report.DataReportManager.ReportPayload samplePayload =
                new com.bjunicom.iptv.report.DataReportManager.ReportPayload(
                        "req_8f9d2a1b4c",
                        "device_profile_init",
                        1761463320000L,
                        null,
                        sampleDevice,
                        sampleEnv
                );

        String jsonString = samplePayload.toJsonString();
        assertTrue(jsonString.contains("\"user_id\":null"));
        assertTrue(jsonString.contains("\"dpr\":2.0"));
        org.json.JSONObject parsedJson = new org.json.JSONObject(jsonString);
        assertEquals("req_8f9d2a1b4c", parsedJson.getString("report_id"));
        assertEquals("device_profile_init", parsedJson.getString("report_type"));
        assertEquals(1761463320000L, parsedJson.getLong("timestamp"));
        assertTrue(parsedJson.isNull("user_id"));

        org.json.JSONObject devObj = parsedJson.getJSONObject("device");
        assertEquals("d4e5f6a7-b8c9-40d1-a2b3-c4d5e6f7a8b9", devObj.getString("device_id"));
        assertEquals("Android", devObj.getString("platform"));
        assertEquals("Xiaomi", devObj.getString("brand"));
        assertEquals("MiBox4", devObj.getString("model"));
        assertEquals("11.0", devObj.getString("os_version"));
        assertEquals(1920, devObj.getInt("screen_width"));
        assertEquals(1080, devObj.getInt("screen_height"));
        assertEquals(2.0, devObj.getDouble("dpr"), 0.001);
        assertEquals(4096, devObj.getLong("ram_mb"));
        assertEquals(16384, devObj.getLong("disk_free_mb"));
        assertFalse(devObj.getBoolean("is_emulator"));
        assertEquals("ExoPlayer", devObj.getString("player_type"));
        assertTrue(devObj.getBoolean("is_hw_decoder"));

        org.json.JSONObject envObj = parsedJson.getJSONObject("env");
        assertEquals("1.0.0", envObj.getString("app_version"));
        assertEquals("102", envObj.getString("build_number"));
        assertEquals("landing_page_a", envObj.getString("channel"));
        assertEquals("Ethernet", envObj.getString("network_type"));
        assertEquals("China Telecom", envObj.getString("carrier"));
        assertEquals("zh-CN", envObj.getString("language"));
        assertEquals("Asia/Shanghai", envObj.getString("timezone"));
        assertEquals("Mozilla/5.0 (Linux; U; Android 11; MiBox4 Build/RQ3A.211001.001)",
                envObj.getString("user_agent"));

        // 3. Verify parsing of server callback 1 (HTTP 201 Created, first report)
        String firstCreatedResponseJson = "{\n" +
                "  \"code\": 0,\n" +
                "  \"message\": \"created\",\n" +
                "  \"data\": {\n" +
                "    \"report_id\": \"req_8f9d2a1b4c\",\n" +
                "    \"device_id\": \"d4e5f6a7-b8c9-40d1-a2b3-c4d5e6f7a8b9\",\n" +
                "    \"is_duplicate\": false,\n" +
                "    \"created_at\": \"2026-10-26T08:35:00.123+08:00\"\n" +
                "  }\n" +
                "}";
        com.bjunicom.iptv.report.DataReportManager.ReportResponse createdResp =
                com.bjunicom.iptv.report.DataReportManager.ReportResponse.parse(firstCreatedResponseJson, 201);
        assertNotNull(createdResp);
        assertTrue(createdResp.isSuccess());
        assertTrue(createdResp.isFirstReportCreated());
        assertFalse(createdResp.isIdempotentDuplicate());
        assertEquals(0, createdResp.code);
        assertEquals("created", createdResp.message);
        assertEquals("req_8f9d2a1b4c", createdResp.reportId);
        assertEquals("d4e5f6a7-b8c9-40d1-a2b3-c4d5e6f7a8b9", createdResp.deviceId);
        assertFalse(createdResp.isDuplicate);
        assertEquals("2026-10-26T08:35:00.123+08:00", createdResp.createdAt);

        // 4. Verify parsing of server callback 2 (HTTP 200 OK, idempotent duplicate retry)
        String duplicateResponseJson = "{\n" +
                "  \"code\": 0,\n" +
                "  \"message\": \"success\",\n" +
                "  \"data\": {\n" +
                "    \"report_id\": \"req_8f9d2a1b4c\",\n" +
                "    \"device_id\": \"d4e5f6a7-b8c9-40d1-a2b3-c4d5e6f7a8b9\",\n" +
                "    \"is_duplicate\": true,\n" +
                "    \"created_at\": \"2026-10-26T08:35:00.123+08:00\"\n" +
                "  }\n" +
                "}";
        com.bjunicom.iptv.report.DataReportManager.ReportResponse dupResp =
                com.bjunicom.iptv.report.DataReportManager.ReportResponse.parse(duplicateResponseJson, 200);
        assertNotNull(dupResp);
        assertTrue(dupResp.isSuccess());
        assertFalse(dupResp.isFirstReportCreated());
        assertTrue(dupResp.isIdempotentDuplicate());
        assertEquals(0, dupResp.code);
        assertEquals("success", dupResp.message);
        assertEquals("req_8f9d2a1b4c", dupResp.reportId);
        assertEquals("d4e5f6a7-b8c9-40d1-a2b3-c4d5e6f7a8b9", dupResp.deviceId);
        assertTrue(dupResp.isDuplicate);
        assertEquals("2026-10-26T08:35:00.123+08:00", dupResp.createdAt);

        // 5. Verify end-to-end HTTP POST with idempotent retry over local ServerSocket
        final java.util.List<String> receivedReportIds = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.List<String> receivedContentTypes = new java.util.concurrent.CopyOnWriteArrayList<>();
        try (java.net.ServerSocket serverSocket = new java.net.ServerSocket(0)) {
            int port = serverSocket.getLocalPort();
            Thread serverThread = new Thread(() -> {
                try {
                    // Attempt 1: simulate network drop / 502 error
                    try (java.net.Socket s1 = serverSocket.accept();
                         java.io.InputStream in1 = s1.getInputStream();
                         java.io.OutputStream out1 = s1.getOutputStream()) {
                        String req1 = readHttpRequest(in1, receivedContentTypes);
                        org.json.JSONObject body1 = new org.json.JSONObject(req1);
                        receivedReportIds.add(body1.getString("report_id"));
                        String errResp = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                        out1.write(errResp.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        out1.flush();
                    }
                    // Attempt 2: return HTTP 200 OK idempotent duplicate response
                    try (java.net.Socket s2 = serverSocket.accept();
                         java.io.InputStream in2 = s2.getInputStream();
                         java.io.OutputStream out2 = s2.getOutputStream()) {
                        String req2 = readHttpRequest(in2, receivedContentTypes);
                        org.json.JSONObject body2 = new org.json.JSONObject(req2);
                        receivedReportIds.add(body2.getString("report_id"));
                        byte[] respBytes = duplicateResponseJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        String okHeader = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: " + respBytes.length + "\r\n" +
                                "Connection: close\r\n\r\n";
                        out2.write(okHeader.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        out2.write(respBytes);
                        out2.flush();
                    }
                } catch (Throwable ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
                MainActivity activity = controller.create().get();
                com.bjunicom.iptv.config.IptvSettings settings = new com.bjunicom.iptv.config.IptvSettings(activity);
                settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV);
                settings.setIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_TELECOM);

                com.bjunicom.iptv.report.DataReportManager manager =
                        com.bjunicom.iptv.report.DataReportManager.getInstance(activity);
                assertTrue(manager.isStartupReportTriggeredInSession());
                String originalUrl = manager.getReportEndpointUrl();
                try {
                    manager.setReportEndpointUrl("http://127.0.0.1:" + port + "/api/v1/report");
                    settings.setPendingReportId("req_8f9d2a1b4c");
                    com.bjunicom.iptv.report.DataReportManager.ReportPayload livePayload =
                            manager.buildDeviceProfileInitPayload();
                    assertEquals("req_8f9d2a1b4c", livePayload.reportId);
                    assertEquals("ExoPlayer", livePayload.device.playerType);
                    assertEquals("China Telecom", livePayload.env.carrier);

                    com.bjunicom.iptv.report.DataReportManager.ReportResponse result =
                            manager.sendReportWithRetry(livePayload, 2, 10L);
                    assertNotNull(result);
                    assertTrue(result.isSuccess());
                    assertTrue(result.isIdempotentDuplicate());
                    assertEquals(2, receivedReportIds.size());
                    // Both initial request and retry must carry the exact same report_id
                    assertEquals("req_8f9d2a1b4c", receivedReportIds.get(0));
                    assertEquals("req_8f9d2a1b4c", receivedReportIds.get(1));
                    assertTrue(receivedContentTypes.get(0).toLowerCase(java.util.Locale.US).contains("application/json"));
                    // Pending report_id is cleared after success and recorded as last success
                    assertEquals("", settings.getPendingReportId());
                    assertEquals("req_8f9d2a1b4c", settings.getLastSuccessReportId());

                    // 6. Verify channel watch duration tracking, 10-min interval constant, and /api/v1/channel payload
                    assertEquals("http://104.223.42.150:8080/api/v1/channel",
                            com.bjunicom.iptv.report.DataReportManager.CHANNEL_REPORT_API_URL);
                    assertEquals(10 * 60 * 1000L,
                            com.bjunicom.iptv.report.DataReportManager.CHANNEL_REPORT_INTERVAL_MS);

                    manager.clearSessionAndPendingWatchedChannels();
                    com.bjunicom.iptv.model.IptvChannel ch1 = new com.bjunicom.iptv.model.IptvChannel();
                    ch1.setDisplayName("CCTV-1综合");
                    ch1.setChannelNumber(1);
                    ch1.setRawUrl("rtp://239.3.1.129:8008");
                    ch1.setResolutionTag("高清");

                    com.bjunicom.iptv.model.IptvChannel ch2 = new com.bjunicom.iptv.model.IptvChannel();
                    ch2.setDisplayName("北京卫视");
                    ch2.setChannelNumber(21);
                    ch2.setRawUrl("rtp://239.3.1.149:8008");
                    ch2.setResolutionTag("4K");

                    manager.onChannelPlaybackStarted(ch1, 10000L);
                    manager.onChannelPlaybackStarted(ch2, 70000L); // ch1 played 60s
                    manager.flushSessionChannelsToPendingQueue(100000L, true); // ch2 played 30s and remains active

                    java.util.List<com.bjunicom.iptv.report.DataReportManager.ChannelWatchRecord> pending =
                            manager.getPendingWatchedChannels();
                    assertEquals(2, pending.size());
                    assertEquals("CCTV-1综合", pending.get(0).channelName);
                    assertEquals(60L, pending.get(0).durationSec);
                    assertEquals("北京卫视", pending.get(1).channelName);
                    assertEquals(30L, pending.get(1).durationSec);

                    com.bjunicom.iptv.report.DataReportManager.ChannelReportPayload chPayload =
                            manager.buildChannelReportPayload("req_ch_001", 1761463920000L);
                    assertNotNull(chPayload);
                    org.json.JSONObject chJson = new org.json.JSONObject(chPayload.toJsonString());
                    assertEquals("req_ch_001", chJson.getString("report_id"));
                    assertEquals("channel_watch", chJson.getString("report_type"));
                    assertEquals(2, chJson.getJSONArray("channels").length());

                    // 7. Verify monotonic 0ms start, anomalous clock jump rejection, persisted record filter, and inflight isolation
                    manager.clearSessionAndPendingWatchedChannels();
                    // 7a. Start at monotonic 0L (cold boot elapsedRealtime) -> 45s playback must be tracked accurately
                    manager.onChannelPlaybackStarted(ch1, 0L);
                    manager.flushSessionChannelsToPendingQueue(45_000L, false);
                    java.util.List<com.bjunicom.iptv.report.DataReportManager.ChannelWatchRecord> zeroStartPending =
                            manager.getPendingWatchedChannels();
                    assertEquals(1, zeroStartPending.size());
                    assertEquals(45L, zeroStartPending.get(0).durationSec);

                    // 7b. Anomalous >24h jump (e.g., 1970 -> 2026 NTP sync) must be discarded rather than polluting duration
                    manager.clearSessionAndPendingWatchedChannels();
                    manager.onChannelPlaybackStarted(ch1, 39_000L);
                    manager.flushSessionChannelsToPendingQueue(1_794_000_000_000L, false);
                    assertTrue(manager.getPendingWatchedChannels().isEmpty());

                    // 7c. Legacy persisted anomalous record (>7 days) must be filtered out on parse
                    String corruptedJson = "[{\"channel_name\":\"CCTV-2\",\"channel_number\":2,\"duration_sec\":1793950591,\"duration_ms\":1793950579079,\"watch_count\":1}]";
                    assertTrue(com.bjunicom.iptv.report.DataReportManager.ChannelWatchRecord
                            .parseListFromJson(corruptedJson).isEmpty());

                    // 7d. In-flight isolation: concurrent flush while batch 1 is in-flight must not duplicate batch 1 or lose batch 2
                    manager.clearSessionAndPendingWatchedChannels();
                    manager.onChannelPlaybackStarted(ch1, 10_000L);
                    manager.flushSessionChannelsToPendingQueue(70_000L, true); // batch 1: ch1=60s
                    com.bjunicom.iptv.report.DataReportManager.ChannelReportPayload inflightBatch1 =
                            manager.prepareInflightChannelReportPayload(1761463920000L);
                    assertNotNull(inflightBatch1);
                    assertEquals(1, inflightBatch1.channels.size());
                    assertEquals(60L, inflightBatch1.channels.get(0).durationSec);
                    assertTrue(manager.getPendingWatchedChannels().isEmpty());

                    // Concurrent flush during HTTP flight produces batch 2 in pending
                    manager.onChannelPlaybackStarted(ch2, 100_000L); // ch1 +30s
                    manager.flushSessionChannelsToPendingQueue(120_000L, false); // ch2 +20s
                    java.util.List<com.bjunicom.iptv.report.DataReportManager.ChannelWatchRecord> batch2Pending =
                            manager.getPendingWatchedChannels();
                    assertEquals(2, batch2Pending.size());
                    assertEquals(30L, batch2Pending.get(0).durationSec);
                    assertEquals(20L, batch2Pending.get(1).durationSec);
                    // Inflight still holds batch 1 with original report_id until acknowledged
                    com.bjunicom.iptv.report.DataReportManager.ChannelReportPayload retryBatch1 =
                            manager.prepareInflightChannelReportPayload(1761463925000L);
                    assertNotNull(retryBatch1);
                    assertEquals(inflightBatch1.reportId, retryBatch1.reportId);
                    assertEquals(60L, retryBatch1.channels.get(0).durationSec);

                    manager.clearSessionAndPendingWatchedChannels();
                } finally {
                    manager.setReportEndpointUrl(originalUrl);
                    settings.setPlayerType(com.bjunicom.iptv.config.IptvSettings.PLAYER_UTV);
                    settings.setIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_UNICOM);
                }
            }
        }
    }

    @Test
    public void testBeijingUnicomTimeshiftLongPressOkSeekBarAndThumbnailPreview() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            activity.onWindowFocusChanged(true);

            com.bjunicom.iptv.repository.ChannelRepository repo =
                    com.bjunicom.iptv.repository.ChannelRepository.getInstance(activity);
            com.bjunicom.iptv.config.IptvSettings settings =
                    new com.bjunicom.iptv.config.IptvSettings(activity);
            activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_UNICOM);

            com.bjunicom.iptv.model.IptvChannel current = activity.getCurrentChannel();
            assertNotNull(current);
            assertTrue("Default Beijing Unicom channel (CCTV-1) must support timeshift",
                    current.supportsTimeshift());
            assertTrue(current.getCatchupSource().contains("61.135.88.136/TVOD/"));

            // Hide initial HUD via BACK key so we are in full-screen playback
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.player_hud_overlay).getVisibility());
            assertFalse(activity.isTimeshiftSeekBarVisible());

            // 1. Long-press OK key for 2 seconds (2000ms) -> timeshift SeekBar and thumbnail preview must appear
            long downTime = android.os.SystemClock.uptimeMillis();
            activity.dispatchKeyEvent(new KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0));
            org.robolectric.shadows.ShadowLooper.idleMainLooper(MainActivity.LONG_PRESS_OK_TIMESHIFT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            activity.dispatchKeyEvent(new KeyEvent(downTime, downTime + MainActivity.LONG_PRESS_OK_TIMESHIFT_MS, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0));

            assertTrue(activity.isTimeshiftSeekBarVisible());
            assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.timeshift_overlay).getVisibility());
            assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.timeshift_thumbnail_container).getVisibility());
            android.widget.SeekBar sbTimeshift = activity.findViewById(R.id.sb_timeshift);
            assertNotNull(sbTimeshift);
            assertEquals(MainActivity.TIMESHIFT_WINDOW_SEC, sbTimeshift.getProgress());
            assertNotNull(activity.getLastTimeshiftThumbnailBitmap());

            long initialLiveEdge = activity.getTimeshiftLiveEdgeEpochMs();
            assertEquals(initialLiveEdge, activity.getTimeshiftTargetEpochMs());

            // 2. Press DPAD_LEFT twice to seek backward (-60 seconds) -> verify SeekBar progress, target time, and thumbnail update
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT));

            assertEquals(MainActivity.TIMESHIFT_WINDOW_SEC - 2 * MainActivity.TIMESHIFT_STEP_SEC, sbTimeshift.getProgress());
            assertEquals(initialLiveEdge - 60_000L, activity.getTimeshiftTargetEpochMs());
            assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.timeshift_thumbnail_container).getVisibility());
            android.widget.TextView tvThumbTime = activity.findViewById(R.id.tv_timeshift_thumb_time);
            assertTrue(tvThumbTime.getText().toString().contains("-01:00"));
            assertNotNull(activity.getLastTimeshiftThumbnailBitmap());
            assertEquals(com.bjunicom.iptv.player.TimeshiftThumbnailExtractor.THUMB_WIDTH,
                    activity.getLastTimeshiftThumbnailBitmap().getWidth());
            assertEquals(com.bjunicom.iptv.player.TimeshiftThumbnailExtractor.THUMB_HEIGHT,
                    activity.getLastTimeshiftThumbnailBitmap().getHeight());

            // 3. Press DPAD_RIGHT once to seek forward (+30 seconds -> -30 seconds from live)
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
            assertEquals(MainActivity.TIMESHIFT_WINDOW_SEC - MainActivity.TIMESHIFT_STEP_SEC, sbTimeshift.getProgress());
            assertEquals(initialLiveEdge - 30_000L, activity.getTimeshiftTargetEpochMs());
            assertTrue(tvThumbTime.getText().toString().contains("-00:30"));

            // 4. Advance looper past debounce (900ms) -> verify timeshift stream URL with playseek= is loaded into player
            org.robolectric.shadows.ShadowLooper.idleMainLooper(1000, java.util.concurrent.TimeUnit.MILLISECONDS);
            assertTrue(activity.isInTimeshiftPlayback());
            IjkVideoView videoView = activity.findViewById(R.id.ijk_video_view);
            assertNotNull(videoView.getPlaybackUri());
            String playingUri = videoView.getPlaybackUri().toString();
            assertTrue("Expected Beijing Unicom ts2hls playseek URL, got: " + playingUri,
                    playingUri.contains("http://61.135.88.136/TVOD/") && playingUri.contains("playseek="));

            // 5. Press BACK to hide timeshift SeekBar
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertFalse(activity.isTimeshiftSeekBarVisible());

            // 6. Verify playback UI containers have translucent backgrounds, 3D edge shadow OutlineProvider & text shadows
            android.view.View topHudBar = activity.findViewById(R.id.top_hud_bar);
            android.view.View bottomHudCard = activity.findViewById(R.id.bottom_hud_card);
            android.view.View drawerPanel = activity.findViewById(R.id.channel_drawer_panel);
            assertNotNull(topHudBar);
            assertNotNull(bottomHudCard);
            assertNotNull(drawerPanel);
            assertTrue(topHudBar.getElevation() >= 16f);
            assertTrue(bottomHudCard.getElevation() >= 18f);
            assertTrue(drawerPanel.getElevation() >= 20f);
            assertNotNull(topHudBar.getOutlineProvider());
            assertNotNull(bottomHudCard.getOutlineProvider());
            assertNotNull(drawerPanel.getOutlineProvider());
            assertTrue(drawerPanel.getClipToOutline());
            assertTrue(((android.view.ViewGroup) drawerPanel).getClipChildren());
            assertTrue(((android.view.ViewGroup) drawerPanel).getClipToPadding());
            android.view.ViewGroup rootContainer = activity.findViewById(R.id.root_container);
            assertTrue(rootContainer.getClipChildren());
            androidx.recyclerview.widget.RecyclerView rvCats = activity.findViewById(R.id.rv_categories);
            androidx.recyclerview.widget.RecyclerView rvChans = activity.findViewById(R.id.rv_channels);
            assertNotNull(rvCats);
            assertNotNull(rvChans);
            assertTrue(rvCats.getClipChildren());
            assertTrue(rvCats.getClipToPadding());
            assertTrue(rvCats.getClipToOutline());
            drawerPanel.setVisibility(android.view.View.VISIBLE);
            drawerPanel.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(456, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY));
            drawerPanel.layout(0, 0, 456, 1080);
            int channelListRightBoundary = rvChans.getRight() - rvChans.getPaddingRight() - 4;
            assertTrue("Category right bound must not exceed channel list right boundary",
                    rvCats.getRight() <= channelListRightBoundary);
            android.widget.TextView tvTopTitle = activity.findViewById(R.id.tv_top_channel_title);
            assertTrue(tvTopTitle.getShadowRadius() > 0f);
        }
    }

    @Test
    public void testChannelListShareUploadFlowFromScannerAndCustomM3u() throws Exception {
        final java.util.List<String> requestPaths = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.List<String> requestBodies = new java.util.concurrent.CopyOnWriteArrayList<>();

        try (java.net.ServerSocket serverSocket = new java.net.ServerSocket(0)) {
            int port = serverSocket.getLocalPort();
            Thread serverThread = new Thread(() -> {
                try {
                    // Request 1: GET /api/v1/channel-lists/check -> exists=true (simulate duplicate name + attributes)
                    try (java.net.Socket s1 = serverSocket.accept();
                         java.io.InputStream in1 = s1.getInputStream();
                         java.io.OutputStream out1 = s1.getOutputStream()) {
                        readHttpRequestWithRequestLine(in1, requestPaths, null);
                        String dupCheckJson = "{\"code\":0,\"message\":\"success\",\"data\":{\"exists\":true,\"is_duplicate\":true,\"file_name\":\"dup_list.m3u\",\"province\":\"北京\",\"city\":\"北京\",\"isp_type\":\"联通\",\"channel_type\":\"直连\",\"existing_id\":9}}";
                        byte[] respBytes = dupCheckJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        String header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + respBytes.length + "\r\nConnection: close\r\n\r\n";
                        out1.write(header.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        out1.write(respBytes);
                        out1.flush();
                    }

                    // Request 2: GET /api/v1/channel-lists/check -> exists=false
                    try (java.net.Socket s2 = serverSocket.accept();
                         java.io.InputStream in2 = s2.getInputStream();
                         java.io.OutputStream out2 = s2.getOutputStream()) {
                        readHttpRequestWithRequestLine(in2, requestPaths, null);
                        String okCheckJson = "{\"code\":0,\"message\":\"success\",\"data\":{\"exists\":false,\"is_duplicate\":false,\"file_name\":\"bj_unicom_timeshift.m3u\",\"province\":\"北京\",\"city\":\"北京\",\"isp_type\":\"联通\",\"channel_type\":\"时移列表\"}}";
                        byte[] respBytes = okCheckJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        String header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + respBytes.length + "\r\nConnection: close\r\n\r\n";
                        out2.write(header.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        out2.write(respBytes);
                        out2.flush();
                    }

                    // Request 3: POST /api/v1/channel-lists/upload -> HTTP 201 Created
                    try (java.net.Socket s3 = serverSocket.accept();
                         java.io.InputStream in3 = s3.getInputStream();
                         java.io.OutputStream out3 = s3.getOutputStream()) {
                        String body = readHttpRequestWithRequestLine(in3, requestPaths, null);
                        requestBodies.add(body);
                        String uploadOkJson = "{\"code\":0,\"message\":\"created\",\"data\":{\"id\":15,\"file_name\":\"bj_unicom_timeshift.m3u\",\"province\":\"北京\",\"city\":\"北京\",\"isp_type\":\"联通\",\"channel_type\":\"时移列表\",\"channel_count\":2,\"file_size\":256,\"created_at\":\"2026-11-07T08:00:00Z\"}}";
                        byte[] respBytes = uploadOkJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        String header = "HTTP/1.1 201 Created\r\nContent-Type: application/json\r\nContent-Length: " + respBytes.length + "\r\nConnection: close\r\n\r\n";
                        out3.write(header.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        out3.write(respBytes);
                        out3.flush();
                    }
                } catch (Throwable ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            try (ActivityController<com.bjunicom.iptv.ui.ScannerActivity> scanCtrl =
                         Robolectric.buildActivity(com.bjunicom.iptv.ui.ScannerActivity.class)) {
                com.bjunicom.iptv.ui.ScannerActivity scannerActivity = scanCtrl.create().start().resume().visible().get();

                com.bjunicom.iptv.report.ChannelListShareManager shareMgr =
                        com.bjunicom.iptv.report.ChannelListShareManager.getInstance(scannerActivity);
                String origCheckUrl = shareMgr.getCheckEndpointUrl();
                String origUploadUrl = shareMgr.getUploadEndpointUrl();
                try {
                    shareMgr.setCheckEndpointUrl("http://127.0.0.1:" + port + "/api/v1/channel-lists/check");
                    shareMgr.setUploadEndpointUrl("http://127.0.0.1:" + port + "/api/v1/channel-lists/upload");

                    // 1. Verify ScannerActivity top bar has "上传至服务器" button (btn_upload_server_m3u)
                    android.widget.Button btnScannerUpload = scannerActivity.findViewById(R.id.btn_upload_server_m3u);
                    assertNotNull(btnScannerUpload);
                    assertEquals("上传至服务器", btnScannerUpload.getText().toString());

                    // 2. Verify scan completion dialog includes "上传至服务器" button and opens upload settings dialog
                    com.bjunicom.iptv.model.IptvChannel ch1 = com.bjunicom.iptv.parser.M3uParser.buildChannel(
                            1,
                            "#EXTINF:-1 tvg-id=\"1\" tvg-name=\"CCTV1\" group-title=\"[高清]央视\" catchup=\"default\" catchup-source=\"rtsp://61.135.88.136/TVOD/88888892/224/3221225880/1.smil?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}\",CCTV-1综合[1][高清]",
                            "rtp://239.3.1.129:8008");
                    ch1.setConnected(true);
                    java.util.List<com.bjunicom.iptv.model.IptvChannel> scannedList = java.util.Collections.singletonList(ch1);
                    scannerActivity.handleScanCompleted(scannedList, new com.bjunicom.iptv.scanner.ScanStatistics());

                    androidx.appcompat.app.AlertDialog completionDialog = scannerActivity.getLastCompletionDialog();
                    assertNotNull(completionDialog);
                    assertEquals("上传至服务器",
                            completionDialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).getText().toString());

                    completionDialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).performClick();
                    org.robolectric.shadows.ShadowLooper.runUiThreadTasks();

                    com.bjunicom.iptv.ui.ChannelListUploadDialogHelper uploadHelper = scannerActivity.getUploadDialogHelper();
                    assertNotNull(uploadHelper);
                    androidx.appcompat.app.AlertDialog uploadDialog = uploadHelper.getActiveUploadDialog();
                    assertNotNull(uploadDialog);
                    assertTrue(uploadDialog.isShowing());

                    // Verify upload settings dialog fields (省、市、运营商类型、频道信息、文件名)
                    assertNotNull(uploadHelper.getProvinceEditText());
                    assertNotNull(uploadHelper.getCityEditText());
                    assertNotNull(uploadHelper.getIspTypeRadioGroup());
                    assertNotNull(uploadHelper.getChannelTypeRadioGroup());
                    assertNotNull(uploadHelper.getFileNameEditText());
                    assertEquals("北京", uploadHelper.getProvinceEditText().getText().toString());
                    assertEquals("北京", uploadHelper.getCityEditText().getText().toString());
                    // Since ch1 has catchup-source, channelType defaults to "时移列表"
                    assertEquals(R.id.rb_upload_channel_timeshift,
                            uploadHelper.getChannelTypeRadioGroup().getCheckedRadioButtonId());
                    uploadDialog.dismiss();

                    // 3. Verify CustomM3uDialogHelper also provides "上传至服务器" button (btn_upload_custom_m3u_server)
                    com.bjunicom.iptv.ui.CustomM3uDialogHelper customHelper =
                            new com.bjunicom.iptv.ui.CustomM3uDialogHelper(scannerActivity, null);
                    customHelper.showUploadAndInspectDialog();
                    org.robolectric.shadows.ShadowLooper.runUiThreadTasks();
                    androidx.appcompat.app.AlertDialog customDialog = customHelper.getActiveDialog();
                    assertNotNull(customDialog);
                    android.widget.Button btnCustomUpload = customDialog.findViewById(R.id.btn_upload_custom_m3u_server);
                    assertNotNull(btnCustomUpload);
                    assertEquals("上传至服务器", btnCustomUpload.getText().toString());
                    customDialog.findViewById(R.id.btn_load_sample_m3u).performClick();
                    btnCustomUpload.performClick();
                    assertNotNull(customHelper.getUploadDialogHelper().getActiveUploadDialog());
                    assertTrue(customHelper.getUploadDialogHelper().getActiveUploadDialog().isShowing());
                    customHelper.getUploadDialogHelper().getActiveUploadDialog().dismiss();
                    customDialog.dismiss();

                    // 4. Test checkAndUploadSync: first with duplicate name -> aborted before upload
                    String m3uContent = "#EXTM3U\n#EXTINF:-1,CCTV-1\nrtp://239.3.1.129:8008\n#EXTINF:-1,CCTV-2\nrtp://239.3.1.130:8008\n";
                    com.bjunicom.iptv.report.ChannelListShareManager.UploadSettings dupSettings =
                            new com.bjunicom.iptv.report.ChannelListShareManager.UploadSettings(
                                    "北京", "北京", "联通", "直连", "dup_list.m3u");
                    com.bjunicom.iptv.report.ChannelListShareManager.ShareResult dupResult =
                            shareMgr.checkAndUploadSync(dupSettings, m3uContent, 2);
                    assertTrue(dupResult.duplicateDetected);
                    assertFalse(dupResult.uploaded);
                    assertEquals(1, requestPaths.size());
                    assertTrue(requestPaths.get(0).startsWith("GET /api/v1/channel-lists/check?"));

                    // 5. Test checkAndUploadSync: non-duplicate name -> check passes, then uploads M3U file stream + metadata
                    com.bjunicom.iptv.report.ChannelListShareManager.UploadSettings okSettings =
                            new com.bjunicom.iptv.report.ChannelListShareManager.UploadSettings(
                                    "北京", "北京", "联通", "时移列表", "bj_unicom_timeshift");
                    assertEquals("bj_unicom_timeshift.m3u", okSettings.fileName);
                    com.bjunicom.iptv.report.ChannelListShareManager.ShareResult okResult =
                            shareMgr.checkAndUploadSync(okSettings, m3uContent, 2);
                    assertFalse(okResult.duplicateDetected);
                    assertTrue(okResult.uploaded);
                    assertNotNull(okResult.uploadResponse);
                    assertEquals(15L, okResult.uploadResponse.id);
                    assertEquals("bj_unicom_timeshift.m3u", okResult.uploadResponse.fileName);
                    assertEquals(3, requestPaths.size());
                    assertTrue(requestPaths.get(1).startsWith("GET /api/v1/channel-lists/check?"));
                    assertTrue(requestPaths.get(2).startsWith("POST /api/v1/channel-lists/upload"));
                    assertEquals(1, requestBodies.size());
                    String multipartPayload = requestBodies.get(0);
                    assertTrue(multipartPayload.contains("name=\"province\""));
                    assertTrue(multipartPayload.contains("北京"));
                    assertTrue(multipartPayload.contains("name=\"isp_type\""));
                    assertTrue(multipartPayload.contains("联通"));
                    assertTrue(multipartPayload.contains("name=\"channel_type\""));
                    assertTrue(multipartPayload.contains("时移列表"));
                    assertTrue(multipartPayload.contains("filename=\"bj_unicom_timeshift.m3u\""));
                    assertTrue(multipartPayload.contains("rtp://239.3.1.129:8008"));

                    // 6. Verify the uploaded channel list is immediately added to ChannelRepository's uploaded channel sources
                    com.bjunicom.iptv.repository.ChannelRepository repo =
                            com.bjunicom.iptv.repository.ChannelRepository.getInstance(scannerActivity);
                    assertEquals(1, repo.getUploadedChannelSources().size());
                    assertEquals("bj_unicom_timeshift.m3u", repo.getUploadedChannelSources().get(0).fileName);
                    assertEquals("北京联通·时移列表", repo.getUploadedChannelSources().get(0).getShortDisplayName());
                    repo.clearUploadedChannelSources();
                } finally {
                    shareMgr.setCheckEndpointUrl(origCheckUrl);
                    shareMgr.setUploadEndpointUrl(origUploadUrl);
                }
            }
        }
    }

    @Test
    public void testHomeChannelSourceListDisplaysAndSwitchesUserUploadedSources() throws Exception {
        String serverListJson = "{\n" +
                "  \"code\": 0,\n" +
                "  \"message\": \"success\",\n" +
                "  \"data\": {\n" +
                "    \"items\": [\n" +
                "      {\n" +
                "        \"id\": 21,\n" +
                "        \"file_name\": \"bj_unicom_timeshift.m3u\",\n" +
                "        \"province\": \"北京\",\n" +
                "        \"city\": \"北京\",\n" +
                "        \"isp_type\": \"联通\",\n" +
                "        \"channel_type\": \"时移列表\",\n" +
                "        \"channel_count\": 2,\n" +
                "        \"file_size\": 256,\n" +
                "        \"m3u_content\": \"#EXTM3U\\n#EXTINF:-1 group-title=\\\"时移专区\\\",CCTV-1时移[1][高清]\\nrtp://239.3.1.129:8008\\n#EXTINF:-1 group-title=\\\"时移专区\\\",北京卫视时移[21][高清]\\nrtp://239.3.1.141:8000\\n\"\n" +
                "      },\n" +
                "      {\n" +
                "        \"id\": 22,\n" +
                "        \"file_name\": \"sh_telecom_proxy.m3u\",\n" +
                "        \"province\": \"上海\",\n" +
                "        \"city\": \"上海\",\n" +
                "        \"isp_type\": \"电信\",\n" +
                "        \"channel_type\": \"经过代理后的\",\n" +
                "        \"channel_count\": 1,\n" +
                "        \"file_size\": 128,\n" +
                "        \"m3u_content\": \"#EXTM3U\\n#EXTINF:-1 group-title=\\\"上海专区\\\",东方卫视[2][高清]\\nhttp://192.168.1.1:8012/rtp/239.253.64.1:5140\\n\"\n" +
                "      }\n" +
                "    ],\n" +
                "    \"total\": 2,\n" +
                "    \"page\": 1,\n" +
                "    \"page_size\": 100\n" +
                "  }\n" +
                "}";

        try (java.net.ServerSocket serverSocket = new java.net.ServerSocket(0)) {
            int port = serverSocket.getLocalPort();
            Thread serverThread = new Thread(() -> {
                try (java.net.Socket s = serverSocket.accept();
                     java.io.InputStream in = s.getInputStream();
                     java.io.OutputStream out = s.getOutputStream()) {
                    readHttpRequestWithRequestLine(in, null, null);
                    byte[] respBytes = serverListJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    String header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                            + respBytes.length + "\r\nConnection: close\r\n\r\n";
                    out.write(header.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.write(respBytes);
                    out.flush();
                } catch (Throwable ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
                MainActivity activity = controller.create().start().resume().visible().get();
                com.bjunicom.iptv.repository.ChannelRepository repo =
                        com.bjunicom.iptv.repository.ChannelRepository.getInstance(activity);
                com.bjunicom.iptv.config.IptvSettings settings =
                        new com.bjunicom.iptv.config.IptvSettings(activity);
                com.bjunicom.iptv.report.ChannelListShareManager shareMgr =
                        com.bjunicom.iptv.report.ChannelListShareManager.getInstance(activity);
                String origListUrl = shareMgr.getListEndpointUrl();
                repo.clearUploadedChannelSources();

                try {
                    shareMgr.setListEndpointUrl("http://127.0.0.1:" + port + "/api/v1/channel-lists");

                    // 1. Fetch user-uploaded channel lists from server
                    java.util.List<com.bjunicom.iptv.report.ChannelListShareManager.SharedChannelListItem> fetched =
                            shareMgr.fetchUploadedChannelListsSync();
                    assertEquals(2, fetched.size());
                    assertEquals(2, repo.getUploadedChannelSources().size());

                    // 2. Verify home page channel source options display user-uploaded sources alongside 北京联通, 北京移动, 北京电信
                    java.util.List<String> options = activity.getIspSwitchOptions();
                    assertEquals(7, options.size());
                    assertTrue(options.get(0).contains("北京联通 IPTV"));
                    assertTrue(options.get(1).contains("北京移动 IPTV"));
                    assertTrue(options.get(2).contains("北京电信 IPTV"));
                    assertTrue(options.get(3).contains("北京三网聚合"));
                    assertTrue(options.get(4).contains("自定义 M3U"));
                    assertEquals("北京联通 IPTV [用户上传 · 时移列表] (bj_unicom_timeshift.m3u · 2 频道)", options.get(5));
                    assertEquals("上海电信 IPTV [用户上传 · 经过代理后的] (sh_telecom_proxy.m3u · 1 频道)", options.get(6));

                    // 3. Click btn_switch_isp on home page top bar -> verify dialog shows all 7 sources
                    android.widget.Button btnSwitchIsp = activity.findViewById(R.id.btn_switch_isp);
                    assertNotNull(btnSwitchIsp);
                    btnSwitchIsp.performClick();
                    assertNotNull(activity.getLastIspSwitchDialog());
                    assertTrue(activity.getLastIspSwitchDialog().isShowing());
                    assertEquals(7, activity.getLastIspSwitchDialog().getListView().getAdapter().getCount());
                    activity.getLastIspSwitchDialog().dismiss();

                    // 4. Switch to the first user-uploaded channel source (index 5 = ISP_USER_UPLOADED_BASE + 0)
                    activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_USER_UPLOADED_BASE);
                    assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_USER_UPLOADED_LIST, settings.getIspProvider());
                    assertEquals(5, repo.getCurrentChannelSourceOptionIndex());
                    assertEquals("北京联通·时移列表", btnSwitchIsp.getText().toString());
                    assertEquals(2, repo.getAllChannels().size());
                    assertEquals("CCTV-1时移", repo.getAllChannels().get(0).getDisplayName());
                    assertTrue(repo.getCategoryGroups().contains("时移专区"));

                    // 5. Switch to the second user-uploaded channel source (index 6 = ISP_USER_UPLOADED_BASE + 1)
                    activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_USER_UPLOADED_BASE + 1);
                    assertEquals(com.bjunicom.iptv.config.IptvSettings.ISP_USER_UPLOADED_LIST, settings.getIspProvider());
                    assertEquals(6, repo.getCurrentChannelSourceOptionIndex());
                    assertEquals("上海电信·经过代理后的", btnSwitchIsp.getText().toString());
                    assertEquals(1, repo.getAllChannels().size());
                    assertEquals("东方卫视", repo.getAllChannels().get(0).getDisplayName());

                    // 6. Verify settings dialog rg_isp_provider also includes the 2 user-uploaded RadioButtons alongside 5 built-in ones
                    activity.showSettingsDialog();
                    assertNotNull(activity.getLastSettingsDialog());
                    android.widget.RadioGroup rgIsp = activity.getLastSettingsDialog().findViewById(R.id.rg_isp_provider);
                    assertNotNull(rgIsp);
                    assertEquals(7, rgIsp.getChildCount());
                    activity.getLastSettingsDialog().dismiss();

                    // 7. Verify ISP_ALL_MERGED also includes user-uploaded channel sources in category tabs alongside 北京联通, 北京移动, 北京电信
                    activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_ALL_MERGED);
                    java.util.List<String> mergedCategories = repo.getCategoryGroups();
                    assertTrue(mergedCategories.contains("北京联通"));
                    assertTrue(mergedCategories.contains("北京移动"));
                    assertTrue(mergedCategories.contains("北京电信"));
                    assertTrue(mergedCategories.contains("北京联通·时移列表"));
                    assertTrue(mergedCategories.contains("上海电信·经过代理后的"));
                } finally {
                    shareMgr.setListEndpointUrl(origListUrl);
                    repo.clearUploadedChannelSources();
                    activity.switchIspProvider(com.bjunicom.iptv.config.IptvSettings.ISP_BEIJING_UNICOM);
                }
            }
        }
    }

    private static String readHttpRequestWithRequestLine(java.io.InputStream in,
                                                         java.util.List<String> requestLinesOut,
                                                         java.util.List<String> contentTypesOut) throws Exception {
        java.io.ByteArrayOutputStream headerBuf = new java.io.ByteArrayOutputStream();
        int b;
        int state = 0;
        while ((b = in.read()) != -1) {
            headerBuf.write(b);
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = 0;
            if (state == 4) break;
        }
        String headers = new String(headerBuf.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        String[] lines = headers.split("\r\n");
        if (lines.length > 0 && requestLinesOut != null) {
            requestLinesOut.add(lines[0]);
        }
        int contentLength = 0;
        for (String line : lines) {
            String lower = line.toLowerCase(java.util.Locale.US);
            if (lower.startsWith("content-length:")) {
                contentLength = Integer.parseInt(line.substring("content-length:".length()).trim());
            } else if (lower.startsWith("content-type:") && contentTypesOut != null) {
                contentTypesOut.add(line.substring("content-type:".length()).trim());
            }
        }
        byte[] body = new byte[contentLength];
        int total = 0;
        while (total < contentLength) {
            int n = in.read(body, total, contentLength - total);
            if (n < 0) break;
            total += n;
        }
        return new String(body, 0, total, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    public void testDoubleClickOkPauseResumeWith3600SlotBufferAndGopEviction() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            activity.onWindowFocusChanged(true);

            IjkVideoView videoView = activity.findViewById(R.id.ijk_video_view);
            SurfaceView surfaceView = (SurfaceView) videoView.getChildAt(0);
            ShadowSurfaceView.FakeSurfaceHolder holder = Shadows.shadowOf(surfaceView).getFakeSurfaceHolder();
            for (SurfaceHolder.Callback cb : holder.getCallbacks()) {
                cb.surfaceCreated(holder);
                cb.surfaceChanged(holder, 1, 1920, 1080);
            }

            // Initially playing: not paused, pause icon hidden, default slot capacity (240)
            assertFalse(activity.isPlaybackPaused());
            assertFalse(activity.isPauseIconVisible());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.iv_pause_icon).getVisibility());
            assertFalse(videoView.isDecoderPaused());
            assertEquals(com.bjunicom.iptv.player.LivePauseFrameBuffer.DEFAULT_SLOT_CAPACITY,
                    videoView.getFrameBufferSlotCapacity());

            // 1. Double-click OK key -> pause decoder, expand frame buffer to 3600 slots, show toast and pause icon
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));

            assertTrue(activity.isPlaybackPaused());
            assertTrue(videoView.isDecoderPaused());
            assertTrue(videoView.getFrameBuffer().isPaused());
            assertEquals(3600, videoView.getFrameBufferSlotCapacity());
            assertEquals(com.bjunicom.iptv.player.LivePauseFrameBuffer.PAUSED_SLOT_CAPACITY,
                    videoView.getFrameBufferSlotCapacity());
            assertTrue(activity.isPauseIconVisible());
            assertEquals(android.view.View.VISIBLE, activity.findViewById(R.id.iv_pause_icon).getVisibility());
            assertEquals("已暂停，最长暂停 1 分钟", org.robolectric.shadows.ShadowToast.getTextOfLatestToast());

            // 2. While paused, incoming stream frames are cached in the 3600-slot memory buffer;
            // when the 3600 slots fill up, video evicts by GOP and audio evicts the exact same duration
            com.bjunicom.iptv.player.LivePauseFrameBuffer frameBuffer = videoView.getFrameBuffer();
            int gopSize = 30; // 30 video frames per GOP (e.g. 1.2s at 25fps, 40ms/frame -> 1,200,000 us per GOP)
            long videoFrameDurUs = 40_000L;
            long audioFrameDurUs = 20_000L; // 20ms per audio frame -> 60 audio frames per 1.2s GOP
            int totalGopsToFill = 3600 / gopSize; // 120 GOPs = 3600 video frames

            for (int g = 0; g < totalGopsToFill; g++) {
                for (int f = 0; f < gopSize; f++) {
                    int frameIdx = g * gopSize + f;
                    boolean isKey = (f == 0);
                    frameBuffer.offerVideoFrame(new byte[]{(byte) g, (byte) f},
                            frameIdx * videoFrameDurUs, videoFrameDurUs, isKey);
                }
                for (int a = 0; a < 60; a++) {
                    int audioIdx = g * 60 + a;
                    frameBuffer.offerAudioFrame(new byte[]{(byte) g, (byte) a},
                            audioIdx * audioFrameDurUs, audioFrameDurUs);
                }
            }

            assertEquals(3600, frameBuffer.getVideoFrameCount());
            assertEquals(7200, frameBuffer.getAudioFrameCount());
            assertEquals(0, frameBuffer.getEvictedGopCount());

            // Push 3601st video frame -> triggers GOP eviction of GOP #0 (30 video frames = 1,200,000 us)
            // and evicts 60 audio frames (1,200,000 us) matching the evicted video GOP duration
            frameBuffer.offerVideoFrame(new byte[]{(byte) 120, 0},
                    3600L * videoFrameDurUs, videoFrameDurUs, true);

            assertEquals(1, frameBuffer.getEvictedGopCount());
            assertEquals(gopSize, frameBuffer.getTotalEvictedVideoFrames());
            assertEquals(60, frameBuffer.getTotalEvictedAudioFrames());
            assertEquals(gopSize * videoFrameDurUs, frameBuffer.getLastEvictedVideoDurationUs());
            assertEquals(frameBuffer.getLastEvictedVideoDurationUs(), frameBuffer.getLastEvictedAudioDurationUs());
            assertEquals(frameBuffer.getTotalEvictedVideoDurationUs(), frameBuffer.getTotalEvictedAudioDurationUs());
            // Video buffer now has 3600 - 30 + 1 = 3571 frames, and its first frame is the keyframe of GOP #1
            assertEquals(3600 - gopSize + 1, frameBuffer.getVideoFrameCount());
            assertNotNull(frameBuffer.peekFirstVideoFrame());
            assertTrue(frameBuffer.peekFirstVideoFrame().isKeyFrame);
            assertEquals(gopSize * videoFrameDurUs, frameBuffer.peekFirstVideoFrame().ptsUs);
            assertNotNull(frameBuffer.peekFirstAudioFrame());
            assertEquals(gopSize * videoFrameDurUs, frameBuffer.peekFirstAudioFrame().ptsUs);

            // 3. Double-click OK key again -> resume playback at 1.5x speed (both video and audio),
            // hide pause icon, and display "1.5x" badge in the bottom-right corner
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));

            assertFalse(activity.isPlaybackPaused());
            assertFalse(videoView.isDecoderPaused());
            assertFalse(videoView.getFrameBuffer().isPaused());
            assertFalse(activity.isPauseIconVisible());
            assertEquals(android.view.View.GONE, activity.findViewById(R.id.iv_pause_icon).getVisibility());

            // Verify 1.5x catch-up playback speed for both video and audio, and "1.5x" UI badge in bottom-right
            assertTrue(activity.isCatchingUpPlayback());
            assertTrue(videoView.isCatchingUp());
            assertEquals(1.5f, videoView.getPlaybackSpeed(), 0.001f);
            assertEquals(1.5f, videoView.getAudioPlaybackSpeed(), 0.001f);
            assertTrue(activity.isCatchupSpeedBadgeVisible());
            android.widget.TextView tvCatchupBadge = activity.findViewById(R.id.tv_catchup_speed_badge);
            assertNotNull(tvCatchupBadge);
            assertEquals(android.view.View.VISIBLE, tvCatchupBadge.getVisibility());
            assertEquals("1.5x", tvCatchupBadge.getText().toString());
            android.widget.FrameLayout.LayoutParams badgeLp =
                    (android.widget.FrameLayout.LayoutParams) tvCatchupBadge.getLayoutParams();
            assertEquals(android.view.Gravity.BOTTOM | android.view.Gravity.END, badgeLp.gravity);

            // 4. Advance catch-up until playback timestamp catches up with live stream timestamp ->
            // speed restores to 1.0x for both video and audio, and bottom-right "1.5x" badge disappears
            long remainingLagUs = frameBuffer.getRemainingCatchUpLagUs();
            assertTrue(remainingLagUs > 0L);
            // At 1.5x playback vs 1.0x live stream (net 0.5x catch-up rate), advancing 2 * remainingLag catches up
            long realTimeToCatchUpMs = (remainingLagUs * 2L) / 1000L + 1000L;
            org.robolectric.shadows.ShadowLooper.idleMainLooper(realTimeToCatchUpMs, java.util.concurrent.TimeUnit.MILLISECONDS);

            assertFalse(videoView.isCatchingUp());
            assertFalse(activity.isCatchingUpPlayback());
            assertEquals(1.0f, videoView.getPlaybackSpeed(), 0.001f);
            assertEquals(1.0f, videoView.getAudioPlaybackSpeed(), 0.001f);
            assertFalse(activity.isCatchupSpeedBadgeVisible());
            assertEquals(android.view.View.GONE, tvCatchupBadge.getVisibility());
        }
    }

    @Test
    public void testAutoStartOnBootSettingAndBootReceiver() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = controller.create().start().resume().visible().get();
            com.bjunicom.iptv.config.IptvSettings settings =
                    new com.bjunicom.iptv.config.IptvSettings(activity);
            settings.setAutoStartOnBoot(false);
            assertFalse(settings.isAutoStartOnBoot());

            // 1. When auto-start on boot is disabled, BootCompletedReceiver must not start MainActivity
            Shadows.shadowOf(activity.getApplication()).clearNextStartedActivities();
            com.bjunicom.iptv.receiver.BootCompletedReceiver receiver =
                    new com.bjunicom.iptv.receiver.BootCompletedReceiver();
            receiver.onReceive(activity, new android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED));
            assertEquals(null, Shadows.shadowOf(activity.getApplication()).getNextStartedActivity());

            // 2. Open settings dialog, check cb_settings_auto_start_boot, and save
            activity.showSettingsDialog();
            androidx.appcompat.app.AlertDialog dialog = activity.getLastSettingsDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());

            android.widget.CheckBox cbAutoStart = dialog.findViewById(R.id.cb_settings_auto_start_boot);
            assertNotNull(cbAutoStart);
            assertFalse(cbAutoStart.isChecked());

            cbAutoStart.setChecked(true);
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick();
            org.robolectric.shadows.ShadowLooper.runUiThreadTasks();

            assertTrue(settings.isAutoStartOnBoot());

            // 3. When auto-start on boot is enabled, BootCompletedReceiver starts MainActivity with NEW_TASK flag
            Shadows.shadowOf(activity.getApplication()).clearNextStartedActivities();
            receiver.onReceive(activity, new android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED));
            android.content.Intent started = Shadows.shadowOf(activity.getApplication()).getNextStartedActivity();
            assertNotNull(started);
            assertEquals(MainActivity.class.getName(), started.getComponent().getClassName());
            assertTrue((started.getFlags() & android.content.Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
            assertTrue(started.getBooleanExtra(
                    com.bjunicom.iptv.receiver.BootCompletedReceiver.EXTRA_FROM_BOOT_COMPLETED, false));

            // Restore default
            settings.setAutoStartOnBoot(false);
        }
    }

    private static String readHttpRequest(java.io.InputStream in,
                                          java.util.List<String> contentTypesOut) throws Exception {
        java.io.ByteArrayOutputStream headerBuf = new java.io.ByteArrayOutputStream();
        int b;
        int state = 0;
        while ((b = in.read()) != -1) {
            headerBuf.write(b);
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = 0;
            if (state == 4) break;
        }
        String headers = new String(headerBuf.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        int contentLength = 0;
        for (String line : headers.split("\r\n")) {
            String lower = line.toLowerCase(java.util.Locale.US);
            if (lower.startsWith("content-length:")) {
                contentLength = Integer.parseInt(line.substring("content-length:".length()).trim());
            } else if (lower.startsWith("content-type:")) {
                contentTypesOut.add(line.substring("content-type:".length()).trim());
            }
        }
        byte[] body = new byte[contentLength];
        int total = 0;
        while (total < contentLength) {
            int n = in.read(body, total, contentLength - total);
            if (n < 0) break;
            total += n;
        }
        return new String(body, 0, total, java.nio.charset.StandardCharsets.UTF_8);
    }
}
