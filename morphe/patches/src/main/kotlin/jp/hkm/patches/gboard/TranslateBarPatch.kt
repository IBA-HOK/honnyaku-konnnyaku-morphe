package jp.hkm.patches.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import jp.hkm.patches.shared.Constants.COMPATIBILITY_GBOARD
import jp.hkm.patches.shared.Constants.GBOARD_PACKAGE_NAME
import org.w3c.dom.Element

private const val INPUT_METHOD_SERVICE_TYPE = "Landroid/inputmethodservice/InputMethodService;"
private const val EDITOR_INFO_TYPE = "Landroid/view/inputmethod/EditorInfo;"
private const val EXTENSION_CLASS_TYPE = "Ljp/hkm/bridge/TranslateBar;"
private const val SHOW_REFERENCE = "$EXTENSION_CLASS_TYPE->show($INPUT_METHOD_SERVICE_TYPE)V"
private const val START_INPUT_REFERENCE =
    "$EXTENSION_CLASS_TYPE->onStartInput($INPUT_METHOD_SERVICE_TYPE$EDITOR_INFO_TYPE" + "Z)V"
private const val HIDE_REFERENCE = "$EXTENSION_CLASS_TYPE->hide($INPUT_METHOD_SERVICE_TYPE)V"
private const val FINISH_INPUT_REFERENCE =
    "$EXTENSION_CLASS_TYPE->onFinishInput($INPUT_METHOD_SERVICE_TYPE)V"
private const val INSETS_TYPE = "Landroid/inputmethodservice/InputMethodService\$Insets;"
private const val INSETS_REFERENCE = "$EXTENSION_CLASS_TYPE->onInsets($INPUT_METHOD_SERVICE_TYPE$INSETS_TYPE)V"

private const val APP_ID = "jp.hkm.gboard"
private const val APP_LABEL = "HKM Keyboard"
private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

private const val ON_START_INPUT_VIEW = "onStartInputView"
private const val ON_WINDOW_SHOWN = "onWindowShown"
private const val ON_WINDOW_HIDDEN = "onWindowHidden"
private const val ON_FINISH_INPUT_VIEW = "onFinishInputView"
private const val ON_FINISH_INPUT = "onFinishInput"

private val START_INPUT_VIEW_PARAMETERS = listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
private val FINISH_INPUT_VIEW_PARAMETERS = listOf("Z")

private data class LifecycleHook(
    val ownerType: String,
    val methodName: String,
    val parameterTypes: List<String>,
    val callReference: String,
)

@Suppress("unused")
val translateBarPatch = patch(
    name = "Translate bar",
    description = "Installs HKM Keyboard alongside Gboard with on-device translation and model settings.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    extendWith("extensions/extension.mpe")

    execute {
        disableSelfSignatureCheck()
        installLifecycleHooks()
        configureStandaloneKeyboard()
        val library = resourceFile("lib/arm64-v8a/libplamo3_nano.so", false)
        library.parentFile.mkdirs()
        val engine = LifecycleHook::class.java.getResourceAsStream("/hkm/libplamo3_nano.so")
            ?: error("Missing ARM64 microPLaMo library in patch bundle")
        engine.use { input -> library.outputStream().use { input.copyTo(it) } }
    }
}

/**
 * Gboard checks its own signing certificate during Application.onCreate and throws
 * "APK is signed by unrecognized certificates". Re-signed APKs crash before any IME
 * lifecycle hook runs. Make SignatureUtils.isSignedBy(Context, String) return true and
 * neutralize legacy inline Arrays.equals checks, while leaving normal initialization
 * (super.c(), Firebase setup, DI) intact.
 */
private fun disableSelfSignatureCheck() {
    val ctx = "Landroid/content/Context;"
    val str = "Ljava/lang/String;"
    var patchedFunction = 0
    var patchedInline = 0

    fun hasString(m: com.android.tools.smali.dexlib2.iface.Method, needle: String): Boolean =
        m.implementation?.instructions?.any { insn ->
            (insn as? ReferenceInstruction)?.reference?.let { ref ->
                ref is StringReference && ref.string.contains(needle)
            } == true
        } ?: false

    classDefForEach { classDef ->
        val isSignatureUtils = classDef.methods.any { hasString(it, "inputmethod/utils/SignatureUtils") }
        val hasUnrecognizedMsg = classDef.methods.any { hasString(it, "APK is signed by unrecognized certificates") }
        if (!isSignatureUtils && !hasUnrecognizedMsg) return@classDefForEach

        val mutableClass = mutableClassDefBy(classDef.type)
        for (method in mutableClass.methods) {
            if (isSignatureUtils &&
                method.returnType == "Z" &&
                method.parameterTypes.map { it.toString() } == listOf(ctx, str)
            ) {
                method.addInstructions(0, "const/4 v0, 0x1\nreturn v0")
                patchedFunction++
            }
            if (method.returnType == "V" && hasString(method, "APK is signed by unrecognized certificates")
            ) {
                val insns = method.implementation!!.instructions.toList()
                for ((index, insn) in insns.withIndex()) {
                    val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
                    val five = insn as? FiveRegisterInstruction
                    if (ref != null && five != null &&
                        ref.definingClass == "Ljava/util/Arrays;" && ref.name == "equals"
                    ) {
                        val regs = "v${five.registerC}, v${five.registerD}"
                        method.replaceInstruction(
                            index,
                            "invoke-static {$regs}, Ljp/hkm/bridge/SignatureBypass;->match([B[B)Z"
                        )
                        patchedInline++
                    }
                }
            }
        }
    }
    check(patchedFunction + patchedInline > 0) {
        "Could not locate Gboard self-signature check (isSignedBy / unrecognized certificates)."
    }
}

/**
 * Calls `TranslateBar.show` when an input view starts (or the IME window becomes visible)
 * and `TranslateBar.hide` when the window is hidden or the input view finishes.
 *
 * The Gboard IME class name is obfuscated and changes between releases. The class is found by
 * walking the superclass chain of every concrete class until `InputMethodService` is reached,
 * and the hooks are injected into the nearest class in that chain that declares the method.
 * Method names for framework callbacks are not obfuscated by R8.
 */
private fun installLifecycleHooks() {
    val superclasses = HashMap<String, String?>()
    classDefForEach { classDef -> superclasses[classDef.type] = classDef.superclass }

    val hooks = linkedSetOf<LifecycleHook>()
    val insetsOwners = linkedSetOf<String>()
    var inputMethodServiceCount = 0

    classDefForEach { classDef ->
        if (classDef.type == INPUT_METHOD_SERVICE_TYPE) return@classDefForEach
        if (AccessFlags.ABSTRACT.isSet(classDef.accessFlags)) return@classDefForEach
        if (!extendsInputMethodService(classDef.type, superclasses)) return@classDefForEach

        inputMethodServiceCount++

        val startHook = findNearestDeclaringHook(
            classDef,
            ON_START_INPUT_VIEW,
            START_INPUT_VIEW_PARAMETERS,
            superclasses,
        )
        if (startHook != null) {
            hooks += LifecycleHook(startHook.ownerType, startHook.methodName, startHook.parameterTypes, START_INPUT_REFERENCE)
        }
        val windowShownHook = findNearestDeclaringHook(classDef, ON_WINDOW_SHOWN, emptyList(), superclasses)
        if (windowShownHook != null) {
            hooks += LifecycleHook(windowShownHook.ownerType, windowShownHook.methodName, windowShownHook.parameterTypes, SHOW_REFERENCE)
        }

        val hideHooks = listOfNotNull(
            findNearestDeclaringHook(classDef, ON_WINDOW_HIDDEN, emptyList(), superclasses),
            findNearestDeclaringHook(
                classDef,
                ON_FINISH_INPUT_VIEW,
                FINISH_INPUT_VIEW_PARAMETERS,
                superclasses,
            ),
        )
        hideHooks.forEach { hook ->
            hooks += LifecycleHook(hook.ownerType, hook.methodName, hook.parameterTypes, HIDE_REFERENCE)
        }
        findNearestDeclaringHook(classDef, "onComputeInsets", listOf(INSETS_TYPE), superclasses)?.let { ins ->
            insetsOwners += ins.ownerType
        }
        findNearestDeclaringHook(classDef, ON_FINISH_INPUT, emptyList(), superclasses)?.let { finish ->
            hooks += LifecycleHook(finish.ownerType, finish.methodName, finish.parameterTypes, FINISH_INPUT_REFERENCE)
        }
    }

    check(inputMethodServiceCount > 0) {
        "No concrete InputMethodService subclass was found in Gboard; the patch cannot hook the IME lifecycle."
    }
    check(hooks.any { it.callReference == START_INPUT_REFERENCE || it.callReference == SHOW_REFERENCE }) {
        "Gboard's InputMethodService declares neither onStartInputView nor onWindowShown."
    }
    check(hooks.any { it.callReference == HIDE_REFERENCE }) {
        "Gboard's InputMethodService declares neither onWindowHidden nor onFinishInputView."
    }

    hooks.forEach { hook ->
        val mutableClass = mutableClassDefBy(hook.ownerType)
        val method = mutableClass.methods.firstOrNull { candidate ->
            candidate.name == hook.methodName &&
                candidate.returnType == "V" &&
                candidate.parameterTypes.map { it.toString() } == hook.parameterTypes &&
                !AccessFlags.STATIC.isSet(candidate.accessFlags) &&
                !AccessFlags.ABSTRACT.isSet(candidate.accessFlags) &&
                candidate.implementation != null
        } ?: error(
            "Lifecycle method ${hook.ownerType}->${hook.methodName}" +
                "(${hook.parameterTypes.joinToString("")})V disappeared while adding the translate bar hook."
        )

        // Use the range form because parameters can be above v15 in methods with many registers.
        // onStartInputView also passes EditorInfo and restarting so a same-editor restart
        // preserves the bar/card without prolonging another field's received text.
        val registers = if (hook.callReference == START_INPUT_REFERENCE) "{p0 .. p2}" else "{p0 .. p0}"
        method.addInstructions(0, "invoke-static/range $registers, ${hook.callReference}")
    }
    for (owner in insetsOwners) {
        val mutableClass = mutableClassDefBy(owner)
        val method = mutableClass.methods.firstOrNull { it.name == "onComputeInsets" } ?: continue
        val instructions = method.implementation!!.instructions
        val returns = instructions.indices.filter {
            instructions[it].opcode == Opcode.RETURN_VOID
        }.sortedDescending()
        for (index in returns) {
            // onInsets takes (InputMethodService, Insets): two adjacent registers p0 and p1 (AA=2).
            method.addInstructions(index, "invoke-static/range {p0 .. p1}, $INSETS_REFERENCE")
        }
    }
}

private fun extendsInputMethodService(
    classType: String,
    superclasses: Map<String, String?>,
): Boolean {
    var current: String? = superclasses[classType] ?: return false
    val visited = mutableSetOf<String>()

    while (current != null && visited.add(current)) {
        if (current == INPUT_METHOD_SERVICE_TYPE) return true
        current = superclasses[current]
    }

    return false
}

private fun findNearestDeclaringHook(
    classDef: ClassDef,
    methodName: String,
    parameterTypes: List<String>,
    superclasses: Map<String, String?>,
): LifecycleHook? {
    var current: ClassDef? = classDef
    val visited = mutableSetOf<String>()

    while (current != null && current.type != INPUT_METHOD_SERVICE_TYPE && visited.add(current.type)) {
        if (current.declaresVoidInstanceMethod(methodName, parameterTypes)) {
            return LifecycleHook(current.type, methodName, parameterTypes, "")
        }
        current = current.superclass?.let { classDefByOrNull(it) }
    }

    return null
}

private fun ClassDef.declaresVoidInstanceMethod(
    methodName: String,
    parameterTypes: List<String>,
): Boolean = methods.any { method ->
    method.name == methodName &&
        method.returnType == "V" &&
        method.parameterTypes.map { it.toString() } == parameterTypes &&
        !AccessFlags.STATIC.isSet(method.accessFlags) &&
        !AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
        method.implementation != null
}

private fun Element.android(key: String) = getAttributeNS(ANDROID_NAMESPACE, key)
    .ifEmpty { getAttribute("android:$key") }

private fun Element.attr(key: String, value: String) =
    setAttributeNS(ANDROID_NAMESPACE, "android:$key", value)

private fun Element.append(tag: String, name: String? = null): Element =
    ownerDocument.createElement(tag).also {
        if (name != null) it.attr("name", name)
        appendChild(it)
    }

private fun configureStandaloneKeyboard() {
    document("AndroidManifest.xml").use { document ->
        val manifest = document.documentElement
        check(manifest.getAttribute("package") == GBOARD_PACKAGE_NAME)
        val app = manifest.childElements("application").single()
        manifest.setAttribute("package", APP_ID)
        // Allow clean in-place updates over earlier standalone HKM Keyboard builds.
        val nextVersionCode = (manifest.android("versionCode").toLongOrNull() ?: 1L) + 1L
        manifest.attr("versionCode", nextVersionCode.toString())
        // This is a user-installed IME, not a replacement for a system keyboard.
        manifest.removeAttribute("coreApp")
        manifest.childElements("original-package").forEach { manifest.removeChild(it) }
        manifest.childElements("uses-sdk").forEach { sdk ->
            val minSdk = sdk.android("minSdkVersion").toIntOrNull() ?: return@forEach
            if (minSdk < 28) sdk.attr("minSdkVersion", "28")
        }
        app.attr("label", APP_LABEL)
        app.attr("allowBackup", "false")
        val permissions = manifest.childElements("permission").associate {
            val name = it.android("name")
            name to "$APP_ID.${name.removePrefix("$GBOARD_PACKAGE_NAME.")}"
        }
        // Only rename identities owned by this app. Never rewrite Java class names or
        // platform permissions such as BIND_INPUT_METHOD and BIND_JOB_SERVICE.
        val elements = document.getElementsByTagName("*")
        for (i in 0 until elements.length) {
            val e = elements.item(i) as Element
            if (e.tagName == "permission" || e.tagName.startsWith("uses-permission")) {
                permissions[e.android("name")]?.let { e.attr("name", it) }
            }
            for (key in listOf("permission", "readPermission", "writePermission")) {
                permissions[e.android(key)]?.let { e.attr(key, it) }
            }
            // A provider in <queries> belongs to another app, not this APK.
            if (e.tagName == "provider" && e.parentNode == app) {
                val authorities = e.android("authorities").split(';').joinToString(";") {
                    if (it == GBOARD_PACKAGE_NAME) APP_ID else "$APP_ID.${it.removePrefix("$GBOARD_PACKAGE_NAME.")}"
                }
                e.attr("authorities", authorities)
            }
            if (e.android("permission") == "android.permission.BIND_INPUT_METHOD") e.attr("label", APP_LABEL)
            if (e.android("taskAffinity").isNotEmpty()) e.attr("taskAffinity", "$APP_ID.settings")
            if (e.android("host") == "deeplink.$GBOARD_PACKAGE_NAME") e.attr("host", "deeplink.$APP_ID")
        }
        // Keep the original settings components, but provide just one home-screen entry.
        for (activity in app.childElements("activity") + app.childElements("activity-alias")) {
            for (filter in activity.childElements("intent-filter")) {
                if (filter.childElements("category").any { it.android("name") == "android.intent.category.LAUNCHER" }) {
                    activity.removeChild(filter)
                }
            }
        }
        if (manifest.childElements("uses-permission").none { it.android("name") == "android.permission.INTERNET" }) {
            manifest.append("uses-permission", "android.permission.INTERNET")
        }
        app.append("activity", "jp.hkm.translator.MainActivity").apply {
            attr("exported", "true")
            attr("theme", "@android:style/Theme.Material.Light.NoActionBar")
            append("intent-filter").apply {
                append("action", "android.intent.action.MAIN")
                append("category", "android.intent.category.LAUNCHER")
            }
        }
        app.append("service", "jp.hkm.translator.TranslationService").attr("exported", "false")
        app.append("service", "jp.hkm.translator.ModelInstallJobService").apply {
            attr("exported", "true")
            attr("permission", "android.permission.BIND_JOB_SERVICE")
        }
        app.append("receiver", "jp.hkm.translator.ModelDownloadReceiver").apply {
            attr("exported", "true")
            append("intent-filter").append("action", "android.intent.action.DOWNLOAD_COMPLETE")
        }
    }
}

private fun Element.childElements(localName: String): List<Element> {
    val children = mutableListOf<Element>()
    for (index in 0 until childNodes.length) {
        val node = childNodes.item(index)
        if (node is Element && node.nodeName == localName) children += node
    }
    return children
}
