package com.example.smarttrafficlight.data.firebase

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener

/**
 * Identitas akun ambulans yang SUDAH divalidasi dari sumber server.
 * Nilai ini tidak pernah berasal dari input pengguna di aplikasi.
 */
data class AmbulanceAccount(
    val uid: String,
    val email: String,
    val ambulanceId: String,
    val ambulanceName: String,
    val role: String
)

sealed class AuthOutcome {
    data class Success(val account: AmbulanceAccount) : AuthOutcome()
    data class Failure(val message: String) : AuthOutcome()
}

/**
 * Login email/password + pembacaan role/identitas.
 *
 * Sumber role/identitas (hanya BACA, dikelola server/dashboard):
 * 1) Custom claims ID token: role, ambulance_id, ambulance_name
 * 2) Jika claims kosong: /ambulance/accounts/{uid}
 *      { role, ambulance_id, ambulance_name, active }
 *
 * APK tidak membuat akun dan tidak menulis role.
 * Catatan: lokasi node pada nomor 2 adalah USULAN, sesuaikan dengan
 * dokumen skema Firebase bersama.
 */
class AuthRepository(
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val database: FirebaseDatabase = FirebaseDatabase.getInstance()
) {

    val currentUser: FirebaseUser? get() = auth.currentUser

    fun signIn(
        email: String,
        password: String,
        onResult: (AuthOutcome) -> Unit
    ) {
        auth.signInWithEmailAndPassword(email.trim(), password)
            .addOnSuccessListener { result ->
                val user = result.user
                if (user == null) {
                    onResult(AuthOutcome.Failure("Login gagal: pengguna tidak ditemukan."))
                } else {
                    loadAccount(user, onResult)
                }
            }
            .addOnFailureListener { error ->
                onResult(AuthOutcome.Failure(mapAuthError(error)))
            }
    }

    /** Memeriksa role + identitas akun yang sedang login. */
    fun loadAccount(
        user: FirebaseUser,
        onResult: (AuthOutcome) -> Unit
    ) {
        if (user.isAnonymous) {
            // Sesi anonim dari versi lama aplikasi tidak boleh dipakai.
            auth.signOut()
            onResult(
                AuthOutcome.Failure(
                    "Sesi anonim lama tidak diizinkan. Silakan login dengan akun ambulans."
                )
            )
            return
        }

        user.getIdToken(true)
            .addOnSuccessListener { tokenResult ->
                val claims = tokenResult.claims
                val claimRole = claims["role"] as? String

                if (claimRole != null) {
                    finishWithValues(
                        user = user,
                        role = claimRole,
                        ambulanceId = claims["ambulance_id"] as? String,
                        ambulanceName = claims["ambulance_name"] as? String,
                        active = (claims["active"] as? Boolean) ?: true,
                        onResult = onResult
                    )
                } else {
                    loadFromDatabase(user, onResult)
                }
            }
            .addOnFailureListener { error ->
                onResult(AuthOutcome.Failure(mapAuthError(error)))
            }
    }

    private fun loadFromDatabase(
        user: FirebaseUser,
        onResult: (AuthOutcome) -> Unit
    ) {
        database.getReference("ambulance").child("accounts").child(user.uid)
            .addListenerForSingleValueEvent(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    finishWithValues(
                        user = user,
                        role = snapshot.child("role").getValue(String::class.java),
                        ambulanceId = snapshot.child("ambulance_id")
                            .getValue(String::class.java),
                        ambulanceName = snapshot.child("ambulance_name")
                            .getValue(String::class.java),
                        active = snapshot.child("active")
                            .getValue(Boolean::class.java) ?: true,
                        onResult = onResult
                    )
                }

                override fun onCancelled(error: DatabaseError) {
                    auth.signOut()
                    onResult(
                        AuthOutcome.Failure(
                            "Tidak dapat membaca data akun: ${error.message}"
                        )
                    )
                }
            })
    }

    private fun finishWithValues(
        user: FirebaseUser,
        role: String?,
        ambulanceId: String?,
        ambulanceName: String?,
        active: Boolean,
        onResult: (AuthOutcome) -> Unit
    ) {
        val failure: String? = when {
            !active -> "Akun ini dinonaktifkan oleh operator."
            role == null -> "Akun belum memiliki role. Hubungi operator."
            role != "ambulance" -> "Akun ini bukan akun ambulans."
            ambulanceId.isNullOrBlank() || ambulanceName.isNullOrBlank() ->
                "Identitas ambulans belum diatur oleh operator."
            else -> null
        }

        if (failure != null) {
            auth.signOut()
            onResult(AuthOutcome.Failure(failure))
            return
        }

        onResult(
            AuthOutcome.Success(
                AmbulanceAccount(
                    uid = user.uid,
                    email = user.email.orEmpty(),
                    ambulanceId = ambulanceId!!,
                    ambulanceName = ambulanceName!!,
                    role = role!!
                )
            )
        )
    }

    fun signOut() {
        auth.signOut()
    }

    fun addAuthStateListener(listener: FirebaseAuth.AuthStateListener) {
        auth.addAuthStateListener(listener)
    }

    fun removeAuthStateListener(listener: FirebaseAuth.AuthStateListener) {
        auth.removeAuthStateListener(listener)
    }

    private fun mapAuthError(error: Exception): String = when (error) {
        is FirebaseNetworkException ->
            "Tidak ada koneksi internet. Periksa jaringan lalu coba lagi."
        is FirebaseTooManyRequestsException ->
            "Terlalu banyak percobaan. Tunggu beberapa menit."
        is FirebaseAuthInvalidUserException -> when (error.errorCode) {
            "ERROR_USER_DISABLED" -> "Akun dinonaktifkan oleh operator."
            "ERROR_USER_TOKEN_EXPIRED", "ERROR_USER_NOT_FOUND" ->
                "Akun tidak ditemukan atau sesi berakhir. Login ulang."
            else -> "Akun tidak valid."
        }
        is FirebaseAuthInvalidCredentialsException ->
            "Email atau kata sandi salah."
        else -> error.localizedMessage ?: "Login gagal."
    }
}
