import NavigatorKit
import SwiftUI

/// The Jellyfin mark and heading over `SignInForm`, from
/// `mobile/components/details/jellyfin-sign-in.tsx`.
struct SignInView: View {
    enum Presentation {
        /// The phone drawer: a glass sheet sized to the form.
        case sheet
        /// The wide-window dialog: a form sheet sized to the form.
        case dialog
        /// A whole screen (tvOS while signed out).
        case page
    }

    var presentation: Presentation = .page

    @Environment(\.dismiss) private var dismiss
    @State private var contentHeight: CGFloat = 0

    var body: some View {
        switch presentation {
        case .page:
            ScrollViewReader { proxy in
                ScrollView {
                    content
                        .padding(.vertical, LayoutMetrics.isTV ? 80 : 48)
                }
                .environment(\.formScrollProxy, proxy)
            }
            .scrollBounceBehavior(.basedOnSize)
            .background(Palette.background)
        case .sheet, .dialog:
            sheet
        }
    }

    /// As in Apple's own sheets, a single-view sheet closes from the leading
    /// edge of its toolbar and has no grabber, since it does not resize. The
    /// sheet keeps the system background: Liquid Glass at this height.
    private var sheet: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                ScrollView {
                    // No bar above the form: the mark sits about as far from
                    // the top edge as the button sits from the bottom edge
                    // (the drawer's bottom includes the home indicator area).
                    content
                        .padding(.top, presentation == .dialog ? 28 : 44)
                        .padding(.bottom, presentation == .dialog ? 24 : 20)
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { contentHeight = $0 }
                }
                .environment(\.formScrollProxy, proxy)
            }
            .scrollBounceBehavior(.basedOnSize)
            .ignoresSafeArea(.container, edges: .top)
            .toolbar {
                #if os(iOS)
                ToolbarItem(placement: .cancellationAction) {
                    Group {
                        if #available(iOS 26, *) {
                            Button("Close", systemImage: "xmark", role: .close) { dismiss() }
                        } else {
                            Button("Close", systemImage: "xmark") { dismiss() }
                        }
                    }
                    .accessibilityIdentifier("sign-in-close")
                }
                #endif
            }
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
        }
        #if os(iOS)
        // The dialog fits the form as well, on windows wide enough for one.
        .frame(idealHeight: contentHeight > 0 ? contentHeight : nil)
        .presentationSizing(.form.fitted(horizontal: false, vertical: true))
        // The drawer fits the form; very large text scrolls inside it.
        .presentationDetents(contentHeight > 0 ? [.height(contentHeight)] : [.medium])
        .presentationDragIndicator(.hidden)
        #endif
    }

    private var content: some View {
        VStack(spacing: presentation == .page ? 28 : 24) {
            VStack(spacing: Spacing.l) {
                JellyfinMark(size: LayoutMetrics.isTV ? 72 : presentation == .page ? 52 : 44)
                    .foregroundStyle(Palette.foreground)
                Text("Sign in to Jellyfin")
                    .navigatorFont(presentation == .page ? .pageHeading : .sheetHeading)
                    .foregroundStyle(Palette.foreground)
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
            }

            SignInForm()
        }
        .padding(.horizontal, presentation == .dialog ? 24 : 20)
        .frame(maxWidth: LayoutMetrics.isTV ? 760 : 440)
        .frame(maxWidth: .infinity)
    }
}

/// The Jellyfin sign-in fields and button, from
/// `mobile/components/details/jellyfin-sign-in.tsx`. A missing address or
/// username turns its field red and shakes it once instead of showing a
/// message; a failed request shows its message above the button. Each field is
/// its own glass capsule. Inline (in Settings) the form sits closer together.
struct SignInForm: View {
    var inline = false

    @Environment(AppModel.self) private var model
    @Environment(HapticsService.self) private var haptics
    @Environment(\.formScrollProxy) private var scrollProxy
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var error: String?
    @State private var working = false
    @State private var missing: Field?
    @State private var shakes = 0
    @FocusState private var focus: Field?

    enum Field: Hashable {
        case address, username, password
    }

    var body: some View {
        VStack(spacing: inline ? Spacing.l : 24) {
            VStack(spacing: Spacing.m) {
                field("Server address", icon: .server, text: $address, field: .address)
                    #if os(iOS)
                    .keyboardType(.URL)
                    .textContentType(.URL)
                    #endif
                field("Username", icon: .user, text: $username, field: .username)
                    .textContentType(.username)
                secureField
            }

            if let error {
                Text(error)
                    .navigatorFont(.notice)
                    .foregroundStyle(Palette.destructive)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .accessibilityIdentifier("sign-in-error")
            }

            Button(action: submit) {
                HStack(spacing: Spacing.s) {
                    if working { ProgressView() }
                    Text("Sign in")
                }
                .frame(maxWidth: .infinity, minHeight: LayoutMetrics.isTV ? nil : 52)
            }
            .pillButton(.action)
            .disabled(working)
            .accessibilityIdentifier("sign-in-submit")
        }
        .onChange(of: focus) { _, field in
            guard let field, let scrollProxy else { return }
            // Let the keyboard inset land first, then bring the field above it.
            Task {
                try? await Task.sleep(for: .milliseconds(300))
                withAnimation(reduceMotion ? nil : .smooth) { scrollProxy.scrollTo(field, anchor: .center) }
            }
        }
    }

    private func field(_ title: String, icon: Lucide, text: Binding<String>, field: Field) -> some View {
        HStack(spacing: Spacing.m) {
            fieldIcon(icon, field: field)
            TextField(title, text: text, prompt: prompt(title, field: field))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($focus, equals: field)
                .submitLabel(.next)
                .onSubmit { focus = field == .address ? .username : .password }
                .onChange(of: text.wrappedValue) { edited(field) }
                .accessibilityIdentifier("sign-in-\(field)")
        }
        .modifier(SignInFieldShell(focused: focus == field, invalid: missing == field, shakes: missing == field ? shakes : 0))
        .id(field)
    }

    private var secureField: some View {
        HStack(spacing: Spacing.m) {
            fieldIcon(.lock, field: .password)
            SecureField("Password", text: $password, prompt: prompt("Password", field: .password))
                .textContentType(.password)
                .focused($focus, equals: .password)
                .submitLabel(.go)
                .onSubmit(submit)
                .onChange(of: password) { edited(.password) }
                .accessibilityIdentifier("sign-in-password")
        }
        .modifier(SignInFieldShell(focused: focus == .password, invalid: false, shakes: 0))
        .id(Field.password)
    }

    private func fieldIcon(_ icon: Lucide, field: Field) -> some View {
        LucideIcon(icon, size: 18, strokeWidth: 2)
            .foregroundStyle(missing == field ? Palette.destructive : focus == field ? Palette.foreground : Palette.mutedForeground)
    }

    private func prompt(_ title: String, field: Field) -> Text {
        Text(title).foregroundStyle(missing == field ? Palette.destructive : Palette.mutedForeground)
    }

    private func edited(_ field: Field) {
        error = nil
        if missing == field { missing = nil }
    }

    private func flagMissing(_ field: Field, message: String) {
        error = nil
        missing = field
        shakes += 1
        focus = field
        AccessibilityNotification.Announcement(message).post()
    }

    private func submit() {
        guard !working else { return }
        if address.trimmingCharacters(in: .whitespaces).isEmpty {
            flagMissing(.address, message: "Enter your server address")
            return
        }
        if username.trimmingCharacters(in: .whitespaces).isEmpty {
            flagMissing(.username, message: "Enter your username")
            return
        }
        haptics.play(.impact)
        working = true
        error = nil
        missing = nil
        focus = nil
        Task {
            defer { working = false }
            do {
                try await model.signIn(address: address, username: username, password: password)
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}

/// The surface behind one sign-in field: an interactive glass capsule (a
/// translucent fill without glass) that a missing value tints red, as in the
/// iOS 27 Apple Account sheet. tvOS keeps the ordinary focusable field. A
/// missing value shakes it once.
private struct SignInFieldShell: ViewModifier {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let focused: Bool
    let invalid: Bool
    let shakes: Int

    func body(content: Content) -> some View {
        shell(content)
            .keyframeAnimator(initialValue: CGFloat.zero, trigger: reduceMotion ? 0 : shakes) { view, offset in
                view.offset(x: offset)
            } keyframes: { _ in
                // A short, damped shake: the iOS cue for a field that needs input.
                for x: CGFloat in [-8, 7, -5, 3, 0] {
                    CubicKeyframe(x, duration: 0.055)
                }
            }
    }

    @ViewBuilder
    private func shell(_ content: Content) -> some View {
        if !LayoutMetrics.isTV {
            let dark = colorScheme == .dark
            content
                .font(TypeRole.body.size(17).font)
                .tint(Palette.foreground)
                .padding(.leading, 18)
                .padding(.trailing, Spacing.m)
                .frame(minHeight: 52)
                .background {
                    Color.clear
                        .glassSurface(
                            in: Capsule(),
                            tint: invalid ? Color(red: 1, green: dark ? 69 / 255 : 59 / 255, blue: dark ? 58 / 255 : 48 / 255, opacity: dark ? 0.22 : 0.16) : nil,
                            interactive: true,
                            fallback: invalid ? .fill(Color(red: 1, green: dark ? 69 / 255 : 59 / 255, blue: dark ? 58 / 255 : 48 / 255, opacity: dark ? 0.16 : 0.1)) : .surface
                        )
                        .allowsHitTesting(false)
                }
        } else {
            content.navigatorField(focused: focused)
        }
    }
}

extension EnvironmentValues {
    /// The scroll view that holds a form, so a focused field can scroll above
    /// the keyboard as mobile's `automaticallyAdjustKeyboardInsets` does.
    @Entry var formScrollProxy: ScrollViewProxy?
}
