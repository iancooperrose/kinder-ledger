package kinderledger.api.web

import kinderledger.api.auth.AppUser
import kinderledger.api.auth.AuthService
import kinderledger.api.auth.CurrentUser
import kinderledger.api.auth.IssuedToken
import kinderledger.api.auth.TokenService
import kinderledger.api.auth.UserNotFoundException
import kinderledger.api.auth.UserRepository
import kinderledger.api.auth.username
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

data class LoginRequest(val username: String, val password: String)
/** `currentPassword` is needed except for the first change after a single-use sign-in (D-91). */
data class ChangePasswordRequest(val currentPassword: String? = null, val newPassword: String)
data class TemporaryPasswordRequest(val temporaryPassword: String)

data class UserView(val username: String, val role: String, val owner: String?, val ownerName: String?, val mustChangePassword: Boolean) {
    companion object {
        fun of(u: AppUser) = UserView(u.username, u.role.name, u.owner?.slug, u.owner?.ownerName, u.mustChangePassword)
    }
}

data class TokenResponse(val token: String, val expiresAt: Instant, val user: UserView) {
    companion object {
        fun of(result: Pair<AppUser, IssuedToken>) = TokenResponse(result.second.token, result.second.expiresAt, UserView.of(result.first))
    }
}

@RestController
@RequestMapping("/api/v1")
class AuthController(private val auth: AuthService, private val users: UserRepository) {

    @PostMapping("/auth/login")
    fun login(@RequestBody body: LoginRequest) = TokenResponse.of(auth.login(body.username, body.password))

    /** Returns a fresh token without the password-change flag. */
    @PostMapping("/auth/password")
    fun changePassword(@AuthenticationPrincipal jwt: Jwt, @RequestBody body: ChangePasswordRequest) =
        TokenResponse.of(auth.changePassword(jwt.username, body.currentPassword, body.newPassword, jwt.getClaimAsBoolean(TokenService.PWD_CHANGE) == true))

    @GetMapping("/me")
    fun me(@AuthenticationPrincipal jwt: Jwt) = UserView.of(users.find(jwt.username) ?: throw UserNotFoundException(jwt.username))

    @PostMapping("/users/{username}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun setTemporaryPassword(@AuthenticationPrincipal jwt: Jwt, @PathVariable username: String, @RequestBody body: TemporaryPasswordRequest) {
        auth.issueSingleUsePassword(CurrentUser.of(jwt).username, username, body.temporaryPassword)
    }
}
