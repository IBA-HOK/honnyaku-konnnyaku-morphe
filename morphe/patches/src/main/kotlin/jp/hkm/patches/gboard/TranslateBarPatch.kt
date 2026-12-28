package jp.hkm.patches.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.ClassDef
import jp.hkm.patches.shared.Constants.COMPATIBILITY_GBOARD
import org.w3c.dom.Element

private const val INPUT_METHOD_SERVICE_TYPE = "Landroid/inputmethodservice/InputMethodService;"
private const val EXTENSION_CLASS_TYPE = "Ljp/hkm/bridge/TranslateBar;"
private const val SHOW_REFERENCE = "$EXTENSION_CLASS_TYPE->show($INPUT_METHOD_SERVICE_TYPE)V"
private const val HIDE_REFERENCE = "$EXTENSION_CLASS_TYPE->hide($INPUT_METHOD_SERVICE_TYPE)V"

private const val COMPANION_PACKAGE = "jp.hkm.translator"
private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

private const val ON_START_INPUT_VIEW = "onStartInputView"
private const val ON_WINDOW_SHOWN = "onWindowShown"
private const val ON_WINDOW_HIDDEN = "onWindowHidden"
private const val ON_FINISH_INPUT_VIEW = "onFinishInputView"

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
    description = "Adds a translation bar above the Gboard keyboard that talks to the jp.hkm.translator companion app.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    extendWith("extensions/extension.mpe")

    execute {
        installLifecycleHooks()
        declareCompanionPackageVisibility()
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
    var inputMethodServiceCount = 0

    classDefForEach { classDef ->
        if (classDef.type == INPUT_METHOD_SERVICE_TYPE) return@classDefForEach
        if (AccessFlags.ABSTRACT.isSet(classDef.accessFlags)) return@classDefForEach
        if (!extendsInputMethodService(classDef.type, superclasses)) return@classDefForEach

        inputMethodServiceCount++

        val showHook =
            findNearestDeclaringHook(
                classDef,
                ON_START_INPUT_VIEW,
                START_INPUT_VIEW_PARAMETERS,
                superclasses,
            )
                ?: findNearestDeclaringHook(classDef, ON_WINDOW_SHOWN, emptyList(), superclasses)
        if (showHook != null) {
            hooks += LifecycleHook(showHook.ownerType, showHook.methodName, showHook.parameterTypes, SHOW_REFERENCE)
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
    }

    check(inputMethodServiceCount > 0) {
        "No concrete InputMethodService subclass was found in Gboard; the patch cannot hook the IME lifecycle."
    }
    check(hooks.any { it.callReference == SHOW_REFERENCE }) {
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

        // Use the range form because p0 can be above v15 in methods with many registers.
        method.addInstructions(0, "invoke-static/range {p0 .. p0}, ${hook.callReference}")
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

/**
 * Android 11+ package visibility: the IME binds to the companion app's TranslationService.
 * Declaring the package in `<queries>` is enough and avoids the QUERY_ALL_PACKAGES permission.
 */
private fun declareCompanionPackageVisibility() {
    document("AndroidManifest.xml").use { document ->
        val manifest = document.documentElement
        val queries = manifest.childElements("queries").firstOrNull()
            ?: document.createElement("queries").also { created ->
                val application = manifest.childElements("application").firstOrNull()
                if (application == null) {
                    manifest.appendChild(created)
                } else {
                    manifest.insertBefore(created, application)
                }
            }

        val alreadyDeclared = queries.childElements("package").any { element ->
            element.androidNameAttribute() == COMPANION_PACKAGE
        }
        if (!alreadyDeclared) {
            queries.appendChild(
                document.createElement("package").also { element ->
                    element.setAttributeNS(ANDROID_NAMESPACE, "android:name", COMPANION_PACKAGE)
                }
            )
        }
    }
}

private fun Element.androidNameAttribute(): String? =
    getAttributeNS(ANDROID_NAMESPACE, "name").takeIf(String::isNotBlank)
        ?: getAttribute("android:name").takeIf(String::isNotBlank)

private fun Element.childElements(localName: String): List<Element> {
    val children = mutableListOf<Element>()
    for (index in 0 until childNodes.length) {
        val node = childNodes.item(index)
        if (node is Element && node.nodeName == localName) children += node
    }
    return children
}
