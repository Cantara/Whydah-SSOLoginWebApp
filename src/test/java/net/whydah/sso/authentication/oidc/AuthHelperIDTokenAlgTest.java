package net.whydah.sso.authentication.oidc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.oauth2.sdk.GeneralException;

public class AuthHelperIDTokenAlgTest {

	@Test
	public void prefersRS256WhenAdvertised() throws Exception {
		assertEquals(JWSAlgorithm.RS256,
				AuthHelper.selectIDTokenJWSAlgorithm(Arrays.asList(JWSAlgorithm.HS256, JWSAlgorithm.ES256, JWSAlgorithm.RS256)));
	}

	@Test
	public void usesES256WhenOnlyES256Advertised() throws Exception {
		assertEquals(JWSAlgorithm.ES256, AuthHelper.selectIDTokenJWSAlgorithm(List.of(JWSAlgorithm.ES256)));
	}

	@Test
	public void skipsHmacAndPicksFirstAsymmetric() throws Exception {
		assertEquals(JWSAlgorithm.PS256,
				AuthHelper.selectIDTokenJWSAlgorithm(Arrays.asList(JWSAlgorithm.HS256, JWSAlgorithm.PS256, JWSAlgorithm.ES256)));
	}

	@Test
	public void rejectsHS256Only() {
		assertThrows(GeneralException.class, () -> AuthHelper.selectIDTokenJWSAlgorithm(List.of(JWSAlgorithm.HS256)));
	}

	@Test
	public void rejectsAllHmacVariants() {
		assertThrows(GeneralException.class, () -> AuthHelper.selectIDTokenJWSAlgorithm(
				List.of(JWSAlgorithm.HS256, JWSAlgorithm.HS384, JWSAlgorithm.HS512)));
	}

	@Test
	public void rejectsNoneOnly() {
		assertThrows(GeneralException.class, () -> AuthHelper.selectIDTokenJWSAlgorithm(List.of(JWSAlgorithm.parse("none"))));
	}

	@Test
	public void rejectsNullList() {
		assertThrows(GeneralException.class, () -> AuthHelper.selectIDTokenJWSAlgorithm(null));
	}

	@Test
	public void rejectsEmptyList() {
		assertThrows(GeneralException.class, () -> AuthHelper.selectIDTokenJWSAlgorithm(Collections.emptyList()));
	}
}
