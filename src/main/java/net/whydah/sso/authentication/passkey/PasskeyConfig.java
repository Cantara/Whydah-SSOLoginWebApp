package net.whydah.sso.authentication.passkey;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

/**
 * Passkey settings, read once from the SSOLWA properties. Passkeys are ON by default and kept in an
 * embedded H2 database file next to the app; set passkey.db.url to use another database.
 *
 *  passkey.enabled             false to turn passkeys off (default true)
 *  passkey.allowed.users       comma-separated usernames; when non-empty ONLY these users may add or use a
 *                              passkey, and the public sign-in page shows no passkey button (staged rollout).
 *  passkey.rp.id               WebAuthn relying-party id. PERMANENT: changing it makes every existing passkey
 *                              unusable. Defaults to the host of myuri.
 *  passkey.origin              comma-separated origins the browser may sign from. Defaults to scheme://host[:port] of myuri.
 *  passkey.rp.name             name the phone or computer shows (default Whydah)
 *  passkey.db.url|user|password  JDBC settings. Default: an H2 file at ./passkeys/passkeys (single server only).
 *  passkey.db.connect_timeout_seconds / passkey.db.socket_timeout_seconds  PostgreSQL only (default 3 / 5)
 *  passkey.password_only.roles comma-separated role names that may never use a passkey (default WhydahUserAdmin)
 *  passkey.cleanup.interval_minutes  how often to remove the passkeys of users deleted in UAS (default 360, 0 = off)
 *
 * Only public keys are stored: the database holds nothing secret.
 */
public final class PasskeyConfig {

	static final String EMBEDDED_URL = "jdbc:h2:file:./passkeys/passkeys;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

	final boolean enabled;
	final Set<String> allowedUsers;
	final String rpId;
	final String rpName;
	final Set<String> origins;
	final String dbUrl;
	final String dbUser;
	final String dbPassword;
	final int dbConnectTimeoutSeconds;
	final int dbSocketTimeoutSeconds;
	final Set<String> passwordOnlyRoles;
	final long cleanupIntervalMinutes;

	public PasskeyConfig(Properties p, String myUri) {
		Properties props = p == null ? new Properties() : p;
		URI u = URI.create(myUri == null || myUri.isBlank() ? "https://localhost/sso/" : myUri.trim());
		String defaultOrigin = u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");

		this.enabled = !"false".equalsIgnoreCase(props.getProperty("passkey.enabled", "true").trim());
		this.allowedUsers = csv(props.getProperty("passkey.allowed.users", ""));
		this.rpId = nonBlank(props.getProperty("passkey.rp.id"), u.getHost());
		this.rpName = nonBlank(props.getProperty("passkey.rp.name"), "Whydah");
		Set<String> o = csv(props.getProperty("passkey.origin", ""));
		this.origins = o.isEmpty() ? Collections.singleton(defaultOrigin) : o;
		this.dbUrl = nonBlank(props.getProperty("passkey.db.url"), EMBEDDED_URL);
		this.dbUser = props.getProperty("passkey.db.user", "").trim();
		this.dbPassword = props.getProperty("passkey.db.password", "");
		this.dbConnectTimeoutSeconds = intProp(props, "passkey.db.connect_timeout_seconds", 3);
		this.dbSocketTimeoutSeconds = intProp(props, "passkey.db.socket_timeout_seconds", 5);
		this.passwordOnlyRoles = csv(props.getProperty("passkey.password_only.roles", "WhydahUserAdmin"));
		long ci;
		try {
			ci = Long.parseLong(props.getProperty("passkey.cleanup.interval_minutes", "360").trim());
		} catch (NumberFormatException e) {
			ci = 360;
		}
		this.cleanupIntervalMinutes = Math.max(0, ci);
	}

	public boolean isOn() {
		return enabled;
	}

	boolean isEmbedded() {
		return dbUrl.startsWith("jdbc:h2:");
	}

	/** May this user use passkeys at all? (Admin roles are checked separately, against UAS.) */
	public boolean allows(String username) {
		if (!enabled || username == null || username.isBlank()) {
			return false;
		}
		return allowedUsers.isEmpty() || allowedUsers.contains(username.trim());
	}

	/** Should the public sign-in page offer passkey sign-in to anyone who visits? */
	public boolean publicLoginOffered() {
		return enabled && allowedUsers.isEmpty();
	}

	public Set<String> passwordOnlyRoles() {
		return passwordOnlyRoles;
	}

	static Set<String> csv(String s) {
		Set<String> out = new LinkedHashSet<>();
		if (s != null) {
			for (String part : s.split(",")) {
				if (!part.trim().isEmpty()) {
					out.add(part.trim());
				}
			}
		}
		return Collections.unmodifiableSet(out);
	}

	private static int intProp(Properties p, String key, int def) {
		try {
			int v = Integer.parseInt(p.getProperty(key, "").trim());
			return v > 0 ? v : def;
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private static String nonBlank(String v, String def) {
		return v == null || v.trim().isEmpty() ? def : v.trim();
	}
}
