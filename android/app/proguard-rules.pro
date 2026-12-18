# Add project specific ProGuard rules here.
# kotlinx-serialization, OkHttp and ZXing ship their own rules in their artifacts, so there is
# nothing to keep by hand so far. If a release build breaks on a class that R8 removed, find it
# in app/build/outputs/mapping/release/usage.txt and add a rule of the form:
# -keep class com.example.Class { *; }

# Tink (pulled in by androidx.security:security-crypto, which encrypts the saved password) is
# annotated with compile-time-only errorprone annotations that it does not ship as a dependency.
# They are not needed at run time; without these lines R8 stops the release build.
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.CheckReturnValue
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn com.google.errorprone.annotations.RestrictedApi
