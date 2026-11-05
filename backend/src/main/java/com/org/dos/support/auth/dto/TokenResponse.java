package com.org.dos.support.auth.dto;

/**
 * Access token response returned upon successful authentication.
 * Refresh token is conveyed via HttpOnly SameSite cookie.
 * Traceability: FR-39, FR-40
 */
public class TokenResponse {

    private String accessToken;
    private String tokenType = "Bearer";
    private long expiresIn;
    private UserProfileResponse user;

    public TokenResponse() {}

    public TokenResponse(String accessToken, long expiresIn, UserProfileResponse user) {
        this.accessToken = accessToken;
        this.tokenType = "Bearer";
        this.expiresIn = expiresIn;
        this.user = user;
    }

    public String getAccessToken() { return accessToken; }
    public void setAccessToken(String accessToken) { this.accessToken = accessToken; }

    public String getTokenType() { return tokenType; }
    public void setTokenType(String tokenType) { this.tokenType = tokenType; }

    public long getExpiresIn() { return expiresIn; }
    public void setExpiresIn(long expiresIn) { this.expiresIn = expiresIn; }

    public UserProfileResponse getUser() { return user; }
    public void setUser(UserProfileResponse user) { this.user = user; }
}
