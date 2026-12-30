package net.whydah.sso.authentication.passkey;

import com.yubico.webauthn.CredentialRepository;
import com.yubico.webauthn.RegisteredCredential;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * The passkey tables: by default an embedded H2 file next to the app (one SSOLWA node), or any
 * PostgreSQL database given in passkey.db.url. The SQL is kept to what both accept.
 * One row per passkey with the PUBLIC key only - nothing secret is stored.
 *
 * Identity is the Whydah uid, never the username: the Yubico library's "username" is our uid
 * everywhere in this class, so a passkey stays tied to the account it was made for even if a
 * username is later reused. The username kept in passkey_user is only the current login name
 * used for the STS logon, and the STS answer is checked against the uid.
 *
 * Plain JDBC with a connection per call (and short timeouts on PostgreSQL), so SSOLWA has no start-up dependency
 * on the database. After a failure the store reports itself unavailable for a minute, so a dead
 * database costs normal sign-ins nothing (the passkey UI is simply hidden).
 */
public class PasskeyStore implements CredentialRepository {
	private static final Logger log = LoggerFactory.getLogger(PasskeyStore.class);
	private static final SecureRandom RANDOM = new SecureRandom();
	static final long BACKOFF_MILLIS = 60_000;

	private final String url;
	private final Properties connProps = new Properties();
	private volatile boolean schemaReady;
	private volatile long lastFailure;

	public record Passkey(String id, String deviceName, Timestamp created, Timestamp lastUsed) {}

	public PasskeyStore(PasskeyConfig c) {
		this.url = c.dbUrl;
		connProps.setProperty("user", c.dbUser);
		connProps.setProperty("password", c.dbPassword);
		if (url.startsWith("jdbc:postgresql:")) {
			// seconds; keep a slow or unreachable database from holding a request thread. H2 rejects unknown settings.
			connProps.setProperty("connectTimeout", String.valueOf(c.dbConnectTimeoutSeconds));
			connProps.setProperty("loginTimeout", String.valueOf(c.dbConnectTimeoutSeconds));
			connProps.setProperty("socketTimeout", String.valueOf(c.dbSocketTimeoutSeconds));
			connProps.setProperty("ApplicationName", "SSOLoginWebApp-passkey");
		}
	}

	/** False for a minute after any database error. */
	public boolean available() {
		return !url.isEmpty() && System.currentTimeMillis() - lastFailure > BACKOFF_MILLIS;
	}

	private Connection conn() throws SQLException {
		if (!available()) {
			throw new SQLException("passkey store backing off after a recent failure");
		}
		try {
			Connection c = DriverManager.getConnection(url, connProps);
			if (!schemaReady) {
				ensureSchema(c);
			}
			return c;
		} catch (SQLException e) {
			failed(e);
			throw e;
		}
	}

	private void failed(Exception e) {
		lastFailure = System.currentTimeMillis();
		log.warn("Passkey store unavailable, passkeys hidden for {}s: {}", BACKOFF_MILLIS / 1000, e.toString());
	}

	private IllegalStateException unavailable(Exception e) {
		// A constraint violation (SQLState class 23) is a bad request, not a sick database.
		if (e instanceof SQLException se && available()
				&& (se.getSQLState() == null || !se.getSQLState().startsWith("23"))) {
			failed(e);
		}
		return new IllegalStateException("passkey store unavailable", e);
	}

	private synchronized void ensureSchema(Connection c) throws SQLException {
		if (schemaReady) {
			return;
		}
		try (Statement s = c.createStatement()) {
			s.execute("CREATE TABLE IF NOT EXISTS passkey_user ("
					+ "uid varchar(255) PRIMARY KEY, "
					+ "user_handle varchar(255) UNIQUE NOT NULL, "
					+ "username varchar(255) NOT NULL, "
					+ "created timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL)");
			s.execute("CREATE TABLE IF NOT EXISTS passkey ("
					+ "credential_id varchar(1024) PRIMARY KEY, "
					+ "user_handle varchar(255) NOT NULL, "
					+ "uid varchar(255) NOT NULL REFERENCES passkey_user(uid), "
					+ "public_key_cose bytea NOT NULL, "
					+ "sign_count bigint DEFAULT 0 NOT NULL, "
					+ "device_name varchar(255), "
					+ "created timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL, "
					+ "last_used timestamp with time zone)");
			s.execute("CREATE INDEX IF NOT EXISTS passkey_uid ON passkey(uid)");
		}
		schemaReady = true;
		log.info("Passkey tables ready");
	}

	// ---------- our own operations ----------

	/** The user's random WebAuthn handle, created on first use; also records their current username. */
	public ByteArray userHandle(String uid, String username) {
		byte[] b = new byte[32];
		RANDOM.nextBytes(b);
		// update-then-insert instead of ON CONFLICT, which H2 does not have
		try (Connection c = conn()) {
			int updated;
			try (PreparedStatement ps = c.prepareStatement("UPDATE passkey_user SET username = ? WHERE uid = ?")) {
				ps.setString(1, username);
				ps.setString(2, uid);
				updated = ps.executeUpdate();
			}
			if (updated == 0) {
				try (PreparedStatement ps = c.prepareStatement("INSERT INTO passkey_user (uid, user_handle, username) VALUES (?, ?, ?)")) {
					ps.setString(1, uid);
					ps.setString(2, new ByteArray(b).getBase64Url());
					ps.setString(3, username);
					ps.executeUpdate();
				} catch (SQLException race) {
					// two first-time requests at once: the other one inserted the row, which is what we wanted
					if (race.getSQLState() == null || !race.getSQLState().startsWith("23")) {
						throw race;
					}
				}
			}
		} catch (SQLException e) {
			throw unavailable(e);
		}
		return getUserHandleForUsername(uid).orElseThrow(() -> new IllegalStateException("no user handle for " + uid));
	}

	/** The username last seen for this uid, used for the STS shared-secret logon. */
	public Optional<String> usernameFor(String uid) {
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("SELECT username FROM passkey_user WHERE uid = ?")) {
			ps.setString(1, uid);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
			}
		} catch (SQLException e) {
			throw unavailable(e);
		}
	}

	public void add(String uid, ByteArray userHandle, ByteArray credentialId, ByteArray publicKeyCose, long signCount, String deviceName) {
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
				"INSERT INTO passkey (credential_id, user_handle, uid, public_key_cose, sign_count, device_name) VALUES (?, ?, ?, ?, ?, ?)")) {
			ps.setString(1, credentialId.getBase64Url());
			ps.setString(2, userHandle.getBase64Url());
			ps.setString(3, uid);
			ps.setBytes(4, publicKeyCose.getBytes());
			ps.setLong(5, signCount);
			ps.setString(6, deviceName);
			ps.executeUpdate();
		} catch (SQLException e) {
			throw unavailable(e);
		}
	}

	public List<Passkey> list(String uid) {
		List<Passkey> out = new ArrayList<>();
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
				"SELECT credential_id, device_name, created, last_used FROM passkey WHERE uid = ? ORDER BY created")) {
			ps.setString(1, uid);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					out.add(new Passkey(rs.getString(1), rs.getString(2), rs.getTimestamp(3), rs.getTimestamp(4)));
				}
			}
		} catch (SQLException e) {
			throw unavailable(e);
		}
		return out;
	}

	public int count(String uid) {
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM passkey WHERE uid = ?")) {
			ps.setString(1, uid);
			try (ResultSet rs = ps.executeQuery()) {
				rs.next();
				return rs.getInt(1);
			}
		} catch (SQLException e) {
			throw unavailable(e);
		}
	}

	/** Removes one of the user's own passkeys. False when it is not theirs or does not exist. */
	public boolean remove(String uid, String credentialId) {
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("DELETE FROM passkey WHERE uid = ? AND credential_id = ?")) {
			ps.setString(1, uid);
			ps.setString(2, credentialId);
			return ps.executeUpdate() == 1;
		} catch (SQLException e) {
			throw unavailable(e);
		}
	}

	/** Every uid that has (or had) a passkey here. */
	public List<String> allUids() {
		List<String> out = new ArrayList<>();
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("SELECT uid FROM passkey_user ORDER BY uid");
				ResultSet rs = ps.executeQuery()) {
			while (rs.next()) {
				out.add(rs.getString(1));
			}
		} catch (SQLException e) {
			throw unavailable(e);
		}
		return out;
	}

	/** Deletes all of a user's passkeys and their handle (for a user deleted in UAS). Returns how many passkeys went. */
	public int removeUser(String uid) {
		try (Connection c = conn()) {
			c.setAutoCommit(false);
			try (PreparedStatement p1 = c.prepareStatement("DELETE FROM passkey WHERE uid = ?");
					PreparedStatement p2 = c.prepareStatement("DELETE FROM passkey_user WHERE uid = ?")) {
				p1.setString(1, uid);
				int n = p1.executeUpdate();
				p2.setString(1, uid);
				p2.executeUpdate();
				c.commit();
				return n;
			} catch (SQLException e) {
				c.rollback();
				throw e;
			}
		} catch (SQLException e) {
			throw unavailable(e);
		}
	}

	public void markUsed(ByteArray credentialId, long signCount) {
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
				"UPDATE passkey SET sign_count = ?, last_used = CURRENT_TIMESTAMP WHERE credential_id = ?")) {
			ps.setLong(1, signCount);
			ps.setString(2, credentialId.getBase64Url());
			ps.executeUpdate();
		} catch (SQLException e) {
			throw unavailable(e);
		}
	}

	// ---------- CredentialRepository (used by the Yubico RelyingParty); "username" = uid ----------

	@Override
	public Set<PublicKeyCredentialDescriptor> getCredentialIdsForUsername(String uid) {
		Set<PublicKeyCredentialDescriptor> out = new HashSet<>();
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("SELECT credential_id FROM passkey WHERE uid = ?")) {
			ps.setString(1, uid);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					out.add(PublicKeyCredentialDescriptor.builder().id(ByteArray.fromBase64Url(rs.getString(1))).build());
				}
			}
		} catch (Exception e) {
			throw unavailable(e);
		}
		return out;
	}

	@Override
	public Optional<ByteArray> getUserHandleForUsername(String uid) {
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("SELECT user_handle FROM passkey_user WHERE uid = ?")) {
			ps.setString(1, uid);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? Optional.of(ByteArray.fromBase64Url(rs.getString(1))) : Optional.empty();
			}
		} catch (Exception e) {
			throw unavailable(e);
		}
	}

	@Override
	public Optional<String> getUsernameForUserHandle(ByteArray userHandle) {
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement("SELECT uid FROM passkey_user WHERE user_handle = ?")) {
			ps.setString(1, userHandle.getBase64Url());
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
			}
		} catch (SQLException e) {
			throw unavailable(e);
		}
	}

	@Override
	public Optional<RegisteredCredential> lookup(ByteArray credentialId, ByteArray userHandle) {
		return lookupAll(credentialId).stream().filter(rc -> rc.getUserHandle().equals(userHandle)).findFirst();
	}

	@Override
	public Set<RegisteredCredential> lookupAll(ByteArray credentialId) {
		Set<RegisteredCredential> out = new HashSet<>();
		try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
				"SELECT user_handle, public_key_cose, sign_count FROM passkey WHERE credential_id = ?")) {
			ps.setString(1, credentialId.getBase64Url());
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					out.add(RegisteredCredential.builder()
							.credentialId(credentialId)
							.userHandle(ByteArray.fromBase64Url(rs.getString(1)))
							.publicKeyCose(new ByteArray(rs.getBytes(2)))
							.signatureCount(rs.getLong(3))
							.build());
				}
			}
		} catch (Exception e) {
			throw unavailable(e);
		}
		return out;
	}
}
