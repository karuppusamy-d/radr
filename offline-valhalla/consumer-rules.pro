# libridehud_valhalla.so binds its JNI entry points by class and method name.
-keepclasseswithmembernames,includedescriptorclasses class net.techbuz.ridehud.offline.valhalla.ValhallaJni {
    native <methods>;
}

# The native code creates this exception through its (int, int, byte[]) constructor.
-keep class net.techbuz.ridehud.offline.valhalla.ValhallaNativeException {
    <init>(int, int, byte[]);
}
