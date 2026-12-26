package com.ubergeek42.WeechatAndroid;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.preference.CheckBoxPreference;
import androidx.preference.DialogFragmentGetter;
import androidx.preference.DialogPreference;
import androidx.preference.FilePreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;
import androidx.preference.RingtonePreferenceFix;
import androidx.preference.SwitchPreferenceCompat;
import androidx.preference.ThemeManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ubergeek42.WeechatAndroid.media.Config;
import com.ubergeek42.WeechatAndroid.service.P;
import com.ubergeek42.WeechatAndroid.upload.HttpUriGetter;
import com.ubergeek42.WeechatAndroid.upload.RequestBodyModifier;
import com.ubergeek42.WeechatAndroid.upload.RequestModifier;
import com.ubergeek42.WeechatAndroid.utils.Utils;
import com.ubergeek42.WeechatAndroid.views.ViewUtilsKt;

import java.util.Set;

import kotlin.Unit;
import okhttp3.HttpUrl;

import static androidx.preference.FontManager2Kt.IMPORT_FONTS_REQUEST_CODE;
import static androidx.preference.FontManager2Kt.importFontsFromResultIntent;
import static androidx.preference.ThemeManagerKt.IMPORT_THEMES_REQUEST_CODE;
import static com.ubergeek42.WeechatAndroid.utils.Constants.*;
import static com.ubergeek42.WeechatAndroid.utils.ThemeFix.fixLightStatusAndNavigationBar;
import static com.ubergeek42.WeechatAndroid.views.FullScreenActivityControllerKt.applyNavigationBarScrim;
import static com.ubergeek42.WeechatAndroid.views.FullScreenActivityControllerKt.onSystemBarsInsetsChanged;
import static com.ubergeek42.WeechatAndroid.views.snackbar.SnackbarsKt.showSnackbar;

public class PreferencesActivity extends AppCompatActivity implements PreferenceFragmentCompat.OnPreferenceStartScreenCallback {
    final static private String KEY = "key";

    final static private int PREF_RINGTONE_ID = 0;
    final static private int PREF_SSH_KEY_ID = 1;
    final static private int PREF_TLS_CLIENT_FILE_ID = 3;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(R.layout.preferences);

        setSupportActionBar(findViewById(R.id.toolbar));
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) actionBar.setDisplayHomeAsUpEnabled(true);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        applyNavigationBarScrim(this, getColor(R.color.primary));
        fixLightStatusAndNavigationBar(this);

        View layout = findViewById(R.id.preferences);
        onSystemBarsInsetsChanged(layout, insets -> {
            layout.setPadding(insets.left, insets.top, insets.right, layout.getPaddingBottom());
            return Unit.INSTANCE;
        });

        // this is exactly the place for the following statement. why? no idea.
        if (savedInstanceState != null)
            return;

        Fragment p = getSupportFragmentManager().findFragmentByTag(null);
        if (p == null) p = new PreferencesFragment();

        String key = getIntent().getStringExtra(KEY);
        if (key != null) {
            Bundle args = new Bundle();
            args.putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, key);
            p.setArguments(args);
        }

        getSupportFragmentManager().beginTransaction()
                .add(R.id.preferences, p, null)
                .commit();
    }

    @Override public boolean onPreferenceStartScreen(PreferenceFragmentCompat preferenceFragmentCompat, PreferenceScreen preferenceScreen) {
        if (PREF_NOTIFICATION_GROUP.equals(preferenceScreen.getKey()) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(intent);
            return true;
        }
        Intent intent = new Intent(PreferencesActivity.this, PreferencesActivity.class);
        intent.putExtra(KEY, preferenceScreen.getKey());
        startActivity(intent);
        return true;
    }

    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            onBackPressed();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (resultCode == RESULT_OK) {
            if (requestCode == IMPORT_FONTS_REQUEST_CODE) {
                importFontsFromResultIntent(this, data);
            } else if (requestCode == IMPORT_THEMES_REQUEST_CODE) {
                ThemeManager.importThemesFromResultIntent(this, data);
            }
        }
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////

    public static class PreferencesFragment extends PreferenceFragmentCompat implements DialogPreference.TargetFragment, Preference.OnPreferenceChangeListener {

        private static final String FRAGMENT_DIALOG_TAG = "android.support.v7.preference.PreferenceFragment.DIALOG";
        private String key;
        private Preference sslGroup = null;
        private Preference sshGroup = null;
        private Preference wsPath = null;

        @NonNull @Override public RecyclerView onCreateRecyclerView(@NonNull LayoutInflater inflater, @NonNull ViewGroup parent, @Nullable Bundle savedInstanceState) {
            RecyclerView rv = super.onCreateRecyclerView(inflater, parent, savedInstanceState);

            rv.setClipToPadding(false);

            onSystemBarsInsetsChanged(rv, insets -> {
                rv.setPadding(rv.getPaddingLeft(), rv.getPaddingTop(), rv.getPaddingRight(), insets.bottom);
                return Unit.INSTANCE;
            });

            return rv;
        }

        // don't check permissions if preference is null, instead use resumePreference
        @Override public void onDisplayPreferenceDialog(Preference preference) {
            final DialogFragment f;

            int code = -1;
            if (preference instanceof FilePreference) {
                switch (preference.getKey()) {
                    case PREF_SSH_KEY_FILE: code = PREF_SSH_KEY_ID; break;
                    case PREF_SSL_CLIENT_CERTIFICATE: code = PREF_TLS_CLIENT_FILE_ID; break;
                }
            }

            if (preference instanceof DialogFragmentGetter) {
                f = makeFragment((DialogFragmentGetter) preference, code);
            } else if (preference instanceof RingtonePreferenceFix) {
                Intent intent = ((RingtonePreferenceFix) preference).makeRingtoneRequestIntent();
                startActivityForResult(intent, PREF_RINGTONE_ID);
                return;
            } else {
                super.onDisplayPreferenceDialog(preference);
                return;
            }

            f.setTargetFragment(this, 0);
            f.show(requireFragmentManager(), FRAGMENT_DIALOG_TAG);
        }

        @Override public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
            onDisplayPreferenceDialog(null);
        }

        // this makes fragment display preferences. key is the key of the preference screen
        // that this fragment is supposed to display. the key is set in activity's onCreate
        @Override public void onCreatePreferences(Bundle bundle, String key) {
            setPreferencesFromResource(R.xml.preferences, this.key = key);

            fixMultiLineTitles(getPreferenceScreen());

            String[] listenTo = {};
            if (PREF_CONNECTION_GROUP.equals(key)) {
                sslGroup = findPreference(PREF_SSL_GROUP);
                sshGroup = findPreference(PREF_SSH_GROUP);
                wsPath = findPreference(PREF_WS_PATH);
                showHideStuff(getPreferenceScreen().getSharedPreferences().getString(PREF_CONNECTION_TYPE, PREF_CONNECTION_TYPE_D));
                setupAccessLocalNetworkGroupAndSwitch();
                listenTo = new String[] {PREF_CONNECTION_TYPE, PREF_HOST, PREF_PORT};
            } else if (PREF_SSH_GROUP.equals(key)) {
                listenTo = new String[]{PREF_SSH_AUTHENTICATION_METHOD, PREF_SSH_HOST, PREF_SSH_PORT};
                switchSshAuthenticationMethodPreferences(null);
            } else if (PREF_PING_GROUP.equals(key))
                listenTo = new String[] {PREF_PING_IDLE, PREF_PING_TIMEOUT};
            else if (PREF_LOOKFEEL_GROUP.equals(key))
                listenTo = new String[] {PREF_TEXT_SIZE, PREF_MAX_WIDTH, PREF_TIMESTAMP_FORMAT, PREF_LINE_HEIGHT, PREF_PARAGRAPH_SPACING};
            else if (PREF_THEME_GROUP.equals(key)) {
                enableDisableThemeSwitch(getPreferenceScreen().getSharedPreferences().getString(PREF_THEME, PREF_THEME_D));
                listenTo = new String[]{PREF_THEME};
            } else if (PREF_BUFFERLIST_GROUP.equals(key)) {
                enableDisableGestureExclusionZoneSwitch();
            } else if (PREF_MEDIA_PREVIEW_GROUP.equals(key)) {
                enableDisableMediaPreviewPreferences(null, null);
                listenTo = new String[]{PREF_MEDIA_PREVIEW_ENABLED_FOR_NETWORK,
                        PREF_MEDIA_PREVIEW_ENABLED_FOR_LOCATION,
                        PREF_MEDIA_PREVIEW_STRATEGIES,
                        PREF_MEDIA_PREVIEW_THUMBNAIL_WIDTH,
                        PREF_MEDIA_PREVIEW_THUMBNAIL_MAX_HEIGHT};
            } else if (PREF_UPLOAD_GROUP.equals(key)) {
                showHideBasicAuthentication(null);
                listenTo = new String[]{
                        PREF_UPLOAD_AUTHENTICATION,
                        PREF_UPLOAD_URI,
                        PREF_UPLOAD_REGEX,
                        PREF_UPLOAD_ADDITIONAL_HEADERS,
                        PREF_UPLOAD_ADDITIONAL_FIELDS};
            }

            for (String p : listenTo)
                findPreference(p).setOnPreferenceChangeListener(this);
        }

        // this only sets the title of the action bar
        @Override public void onActivityCreated(Bundle savedInstanceState) {
            ActionBar actionBar = ((AppCompatActivity) requireActivity()).getSupportActionBar();
            if (actionBar != null)
                actionBar.setTitle((key == null) ? getString(R.string.menu__preferences) : findPreference(key).getTitle());
            super.onActivityCreated(savedInstanceState);
        }

        @Override public void onResume() {
            super.onResume();
            if (PREF_CONNECTION_GROUP.equals(key)) checkUncheckAccessLocalNetworkSwitch();
        }

        // this is required for RingtonePreferenceFix, which requires an activity to operate
        @Override public void onActivityResult(int requestCode, int resultCode, Intent data) {
            super.onActivityResult(requestCode, resultCode, data);
            if (resultCode == RESULT_OK) {
                switch (requestCode) {
                    case PREF_RINGTONE_ID: ((RingtonePreferenceFix) findPreference(PREF_NOTIFICATION_SOUND)).onActivityResult(data); break;
                    case PREF_SSH_KEY_ID: ((FilePreference) findPreference(PREF_SSH_KEY_FILE)).onActivityResult(data); break;
                    case PREF_TLS_CLIENT_FILE_ID: ((FilePreference) findPreference(PREF_SSL_CLIENT_CERTIFICATE)).onActivityResult(data); break;
                }
            }
        }

        @Override public boolean onPreferenceChange(Preference preference, Object o) {
            String key = preference.getKey();
            boolean valid = true;
            int errorResource = -1;

            try {
                if (Utils.isAnyOf(key, PREF_HOST, PREF_SSH_HOST)) {
                    valid = !((String) o).contains(" ");
                    errorResource = R.string.error__pref__no_spaces_allowed_in_hostnames;
                } else if (PREF_UPLOAD_URI.equals(key)) {
                    if (!TextUtils.isEmpty((String) o)) HttpUrl.get((String) o);
                } else if (PREF_SSH_AUTHENTICATION_METHOD.equals(key)) {
                    switchSshAuthenticationMethodPreferences((String) o);
                } else if (Utils.isAnyOf(key, PREF_TEXT_SIZE, PREF_MAX_WIDTH, PREF_PORT, PREF_SSH_PORT, PREF_PING_IDLE, PREF_PING_TIMEOUT)) {
                    valid = Utils.isAllDigits((String) o);
                    errorResource = R.string.error__pref__invalid_number;
                } else if (PREF_LINE_HEIGHT.equals(key)) {
                    float height = Float.parseFloat((String) o);
                    if (height <= 0) throw new IllegalArgumentException("Line height must be > 0");
                } else if (PREF_PARAGRAPH_SPACING.equals(key)) {
                    Float.parseFloat((String) o);
                } else if (PREF_TIMESTAMP_FORMAT.equals(key)) {
                    valid = Utils.isValidTimestampFormat((String) o);
                    errorResource = R.string.error__pref__invalid_timestamp_format;
                } else if (PREF_CONNECTION_TYPE.equals(key)) {
                    showHideStuff((String) o);
                } else if (PREF_THEME.equals(key)) {
                    enableDisableThemeSwitch((String) o);
                } else if (PREF_MEDIA_PREVIEW_ENABLED_FOR_NETWORK.equals(key)) {
                    enableDisableMediaPreviewPreferences((String) o, null);
                } else if (PREF_MEDIA_PREVIEW_ENABLED_FOR_LOCATION.equals(key)) {
                    enableDisableMediaPreviewPreferences(null, (Set) o);
                } else if (PREF_MEDIA_PREVIEW_STRATEGIES.equals(key)) {
                    // this method will show a toast on error
                    valid = Config.parseConfigSafe((String) o) != null;
                } else if (PREF_UPLOAD_AUTHENTICATION.equals(key)) {
                    showHideBasicAuthentication((String) o);
                } else if (PREF_MEDIA_PREVIEW_THUMBNAIL_WIDTH.equals(key)) {
                    float thumbnailWidth = P._1dp * Float.parseFloat((String) o);
                    if (thumbnailWidth <= 0) throw new IllegalArgumentException("Thumbnail width must be > 0");
                    if (thumbnailWidth > (ViewUtilsKt.calculateApproximateWeaselWidth(requireActivity()) * 0.9)) throw new IllegalArgumentException("Thumbnail width must be less than screen width");
                } else if (PREF_MEDIA_PREVIEW_THUMBNAIL_MAX_HEIGHT.equals(key)) {
                    float thumbnailMaxHeight = P._1dp * Float.parseFloat((String) o);
                    if (thumbnailMaxHeight <= 0) throw new IllegalArgumentException("Thumbnail max height must be > 0");
                } else if (PREF_UPLOAD_REGEX.equals(key)) {
                    if (((String) o).length() > 0) {
                        HttpUriGetter.fromRegex((String) o);
                    }
                } else if (PREF_UPLOAD_ADDITIONAL_HEADERS.equals(key)) {
                    RequestModifier.additionalHeaders((String) o);
                } else if (PREF_UPLOAD_ADDITIONAL_FIELDS.equals(key)) {
                    RequestBodyModifier.additionalFields((String) o);
                }
            } catch (Exception e) {
                valid = false;
                showSnackbar(this, e);
            }

            if (!valid && errorResource != -1)
                showSnackbar(this, errorResource);
            return valid;
         }

        // this hides and shows ssl / websocket / ssh preference screens
        // must not be called when the settings do not exist in the tree
        private void showHideStuff(String type) {
            sslGroup.setVisible(Utils.isAnyOf(type, PREF_TYPE_SSL, PREF_TYPE_WEBSOCKET_SSL));
            sshGroup.setVisible(PREF_TYPE_SSH.equals(type));
            wsPath.setVisible(Utils.isAnyOf(type, PREF_TYPE_WEBSOCKET, PREF_TYPE_WEBSOCKET_SSL));
        }

        private void switchSshAuthenticationMethodPreferences(@Nullable String method) {
            if (method == null) method = getPreferenceScreen().getSharedPreferences().getString(
                    PREF_SSH_AUTHENTICATION_METHOD, PREF_SSH_AUTHENTICATION_METHOD_D);
            boolean key = PREF_SSH_AUTHENTICATION_METHOD_KEY.equals(method);
            findPreference(PREF_SSH_KEY_FILE).setVisible(key);
            findPreference(PREF_SSH_PASSWORD).setVisible(!key);
        }

        // visually disable and uncheck the theme switch preference if the theme is chosen by system
        private void enableDisableThemeSwitch(String theme) {
            CheckBoxPreference themeSwitchPreference = getPreferenceScreen().findPreference(PREF_THEME_SWITCH);
            if (themeSwitchPreference == null) return;

            boolean system = PREF_THEME_SYSTEM.equals(theme);
            themeSwitchPreference.setEnabled(!system);
            if (system) themeSwitchPreference.setChecked(false);
        }

        private void enableDisableGestureExclusionZoneSwitch() {
            Preference p = getPreferenceScreen().findPreference(PREF_USE_GESTURE_EXCLUSION_ZONE);
            if (p != null) p.setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
        }

        private void enableDisableMediaPreviewPreferences(String network, Set location) {
            if (network == null) network = getPreferenceScreen().getSharedPreferences().getString(
                    PREF_MEDIA_PREVIEW_ENABLED_FOR_NETWORK, PREF_MEDIA_PREVIEW_ENABLED_FOR_NETWORK_D);
            if (location == null) location = getPreferenceScreen().getSharedPreferences().getStringSet(
                    PREF_MEDIA_PREVIEW_ENABLED_FOR_LOCATION, PREF_MEDIA_PREVIEW_ENABLED_FOR_LOCATION_D);
            boolean networkEnabled = !PREF_MEDIA_PREVIEW_ENABLED_FOR_NETWORK_NEVER.equals(network);
            boolean locationEnabled = !location.isEmpty();

            for (String key : new String[] {
                    PREF_MEDIA_PREVIEW_SECURE_REQUEST,
                    PREF_MEDIA_PREVIEW_HELP,
                    PREF_MEDIA_PREVIEW_STRATEGIES,
                    PREF_MEDIA_PREVIEW_ADVANCED_GROUP
            }) {
                Preference p = findPreference(key);
                if (p != null) p.setEnabled(networkEnabled && locationEnabled);
            }

            Preference p = findPreference(PREF_MEDIA_PREVIEW_ENABLED_FOR_LOCATION);
            if (p != null) p.setEnabled(networkEnabled);
        }

        private void showHideBasicAuthentication(@Nullable String authentication) {
            if (authentication == null)
                authentication = getPreferenceScreen().getSharedPreferences().getString(
                        PREF_UPLOAD_AUTHENTICATION, PREF_UPLOAD_AUTHENTICATION_D);
            boolean basic = PREF_UPLOAD_AUTHENTICATION_BASIC.equals(authentication);
            Preference p = findPreference(PREF_UPLOAD_AUTHENTICATION_BASIC_USER);
            if (p != null) p.setVisible(basic);
            p = findPreference(PREF_UPLOAD_AUTHENTICATION_BASIC_PASSWORD);
            if (p != null) p.setVisible(basic);
        }

        private static final boolean CAN_REQUEST_ACCESS_LOCAL_NETWORK = Build.VERSION.SDK_INT >= 37;

        /// Only shown on API 37 and beyond. Below, local network access doesn't need a permission.
        ///
        /// On tap,
        ///   * If off, show the permission dialog.
        ///     If the user repeatedly chooses to deny the permission, the dialog is not shown;
        ///     this situation is not handled in any way for simplicity.
        ///   * If on, the user is taken to the App info system screen,
        ///     which is as close as we can get to the permission in there.
        ///     From there, they can deny the permission, which kills the process.
        ///
        /// In both cases [onResume] is eventually called, so we simply use that to set the switch,
        /// ignoring the permission request code.
        ///
        /// TODO Rework this to request the permission when actually attempting to connect via LAN.
        ///   At the time, it's problematic, as
        ///   * our connectivity code is Android-agnostic
        ///     and `android_getnetworkblockedreason` is Android-specific, and
        ///   * Happy Eyeballs opens multiple sockets
        ///     and it's not clear how error detection should be handled in this case.
        private void setupAccessLocalNetworkGroupAndSwitch() {
            PreferenceGroup group = getPreferenceScreen().findPreference(PREF_CONNECTION_ACCESS_LOCAL_NETWORK_GROUP);
            if (group != null) group.setVisible(CAN_REQUEST_ACCESS_LOCAL_NETWORK);

            if (CAN_REQUEST_ACCESS_LOCAL_NETWORK) {
                SwitchPreferenceCompat preference = getPreferenceScreen().findPreference(PREF_CONNECTION_ACCESS_LOCAL_NETWORK);
                if (preference != null) {
                    preference.setOnPreferenceChangeListener((p, newValue) -> {
                        boolean isChecked = (Boolean) newValue;
                        if (isChecked) {
                            requireActivity().requestPermissions(new String[]{Manifest.permission.ACCESS_LOCAL_NETWORK}, 0);
                        } else {
                            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                            intent.setData(Uri.fromParts("package", requireContext().getPackageName(), null));
                            startActivity(intent);
                        }
                        return false; // Don't toggle the switch until action is taken.
                    });
                }
            }
        }

        private void checkUncheckAccessLocalNetworkSwitch() {
            if (CAN_REQUEST_ACCESS_LOCAL_NETWORK) {
                SwitchPreferenceCompat preference = getPreferenceScreen().findPreference(PREF_CONNECTION_ACCESS_LOCAL_NETWORK);
                if (preference != null) {
                    int checkResult = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_LOCAL_NETWORK);
                    preference.setChecked(checkResult == PackageManager.PERMISSION_GRANTED);
                }
            }
        }

        // recursively make all currently visible preference titles multiline
        private static void fixMultiLineTitles(PreferenceGroup screen) {
            for (int i = 0; i < screen.getPreferenceCount(); i++) {
                Preference p = screen.getPreference(i);
                p.setSingleLineTitle(false);
                if (p instanceof PreferenceGroup && !(p instanceof PreferenceScreen)) fixMultiLineTitles((PreferenceGroup) p);
            }
        }

        DialogFragment makeFragment(DialogFragmentGetter preference, int code) {
            DialogFragment fragment = preference.getDialogFragment();
            Bundle bundle = new Bundle(1);
            bundle.putString("key", ((Preference) preference).getKey());
            if (code != -1) bundle.putInt("code", code);
            fragment.setArguments(bundle);
            return fragment;
        }
    }
}