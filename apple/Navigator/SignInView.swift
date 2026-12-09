import NavigatorKit
import SwiftUI

struct SignInView: View {
    var body: some View {
        ScrollView {
            VStack(spacing: Spacing.xxl) {
                VStack(spacing: Spacing.m) {
                    LucideIcon(.tv, size: LayoutMetrics.isTV ? 72 : 44, strokeWidth: 1.75)
                        .foregroundStyle(Palette.foreground)
                    Text("Sign in to Jellyfin")
                        .navigatorFont(.pageHeading)
                        .foregroundStyle(Palette.foreground)
                        .accessibilityAddTraits(.isHeader)
                }

                SignInForm()
            }
            .padding(20)
            .frame(maxWidth: LayoutMetrics.isTV ? 760 : 440)
            .frame(maxWidth: .infinity)
            .padding(.vertical, LayoutMetrics.isTV ? 80 : 48)
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(Palette.background)
    }
}

struct SignInForm: View {
    var inline = false

    @Environment(AppModel.self) private var model

    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var error: String?
    @State private var working = false
    @FocusState private var focus: Field?

    enum Field: Hashable {
        case address, username, password
    }

    var body: some View {
        VStack(spacing: 24) {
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

            Button(action: submit) {
                HStack(spacing: Spacing.s) {
                    if working { ProgressView() }
                    Text("Sign in")
                }
                .frame(maxWidth: .infinity)
            }
            .pillButton(.action)
            .disabled(working)
            .accessibilityIdentifier("sign-in-submit")

            if let error {
                Text(error)
                    .navigatorFont(.notice)
                    .foregroundStyle(Palette.destructive)
                    .multilineTextAlignment(.center)
                    .accessibilityIdentifier("sign-in-error")
            }
        }
    }

    private func field(_ title: String, icon: Lucide, text: Binding<String>, field: Field) -> some View {
        HStack(spacing: Spacing.m) {
            LucideIcon(icon, size: 18)
                .foregroundStyle(Palette.mutedForeground)
            TextField(title, text: text, prompt: navigatorPrompt(title))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($focus, equals: field)
                .submitLabel(.next)
                .onSubmit { focus = field == .address ? .username : .password }
                .accessibilityIdentifier("sign-in-\(field)")
        }
        .jellyfinSignInField(inline: inline, focused: focus == field)
    }

    private var secureField: some View {
        HStack(spacing: Spacing.m) {
            LucideIcon(.lock, size: 18)
                .foregroundStyle(Palette.mutedForeground)
            SecureField("Password", text: $password, prompt: navigatorPrompt("Password"))
                .textContentType(.password)
                .focused($focus, equals: .password)
                .submitLabel(.go)
                .onSubmit(submit)
                .accessibilityIdentifier("sign-in-password")
        }
        .jellyfinSignInField(inline: inline, focused: focus == .password)
    }

    private func submit() {
        guard !working else { return }
        if address.trimmingCharacters(in: .whitespaces).isEmpty {
            focus = .address
            error = "Enter your server address."
            return
        }
        if username.trimmingCharacters(in: .whitespaces).isEmpty {
            focus = .username
            error = "Enter your username."
            return
        }
        working = true
        error = nil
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

private extension View {
    @ViewBuilder
    func jellyfinSignInField(inline: Bool, focused: Bool) -> some View {
        if inline && !LayoutMetrics.isTV {
            self
                .font(TypeRole.body.size(17).font)
                .tint(Palette.primary)
                .padding(.horizontal, 18)
                .frame(minHeight: 52)
                .background {
                    Color.clear
                        .glassSurface(in: Capsule(), interactive: true, fallback: .surface)
                        .allowsHitTesting(false)
                }
        } else {
            navigatorField(focused: focused)
        }
    }
}
