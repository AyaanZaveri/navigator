import NavigatorKit
import SwiftUI

struct SignInView: View {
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
        ScrollView {
            VStack(spacing: 24) {
                VStack(spacing: 12) {
                    Image(systemName: "play.tv")
                        .font(.system(size: LayoutMetrics.isTV ? 72 : 44, weight: .regular))
                        .accessibilityHidden(true)
                    Text("Sign in to Jellyfin")
                        .font(.system(size: LayoutMetrics.isTV ? 44 : 22, weight: .semibold))
                        .accessibilityAddTraits(.isHeader)
                }

                VStack(spacing: 12) {
                    field("Server address", systemImage: "server.rack", text: $address, field: .address)
                        #if os(iOS)
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        #endif
                    field("Username", systemImage: "person", text: $username, field: .username)
                        .textContentType(.username)
                    secureField
                }

                Button(action: submit) {
                    HStack(spacing: 8) {
                        if working { ProgressView().tint(.black) }
                        Text("Sign in")
                    }
                    .frame(maxWidth: .infinity)
                }
                .pillButton()
                .disabled(working)
                .accessibilityIdentifier("sign-in-submit")

                if let error {
                    Text(error)
                        .font(.callout)
                        .foregroundStyle(.red)
                        .multilineTextAlignment(.center)
                        .accessibilityIdentifier("sign-in-error")
                }
            }
            .padding(20)
            .frame(maxWidth: LayoutMetrics.isTV ? 760 : 440)
            .frame(maxWidth: .infinity)
            .padding(.vertical, LayoutMetrics.isTV ? 80 : 48)
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(Color.black)
    }

    private func field(_ title: String, systemImage: String, text: Binding<String>, field: Field) -> some View {
        HStack(spacing: 12) {
            Image(systemName: systemImage)
                .foregroundStyle(.secondary)
                .frame(width: 22)
                .accessibilityHidden(true)
            TextField(title, text: text)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($focus, equals: field)
                .submitLabel(.next)
                .onSubmit { focus = field == .address ? .username : .password }
                .accessibilityIdentifier("sign-in-\(field)")
        }
        .fieldSurface()
    }

    private var secureField: some View {
        HStack(spacing: 12) {
            Image(systemName: "lock")
                .foregroundStyle(.secondary)
                .frame(width: 22)
                .accessibilityHidden(true)
            SecureField("Password", text: $password)
                .textContentType(.password)
                .focused($focus, equals: .password)
                .submitLabel(.go)
                .onSubmit(submit)
                .accessibilityIdentifier("sign-in-password")
        }
        .fieldSurface()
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
    func fieldSurface() -> some View {
        #if os(tvOS)
        self
        #else
        self
            .font(.system(size: 17))
            .padding(.horizontal, 18)
            .frame(minHeight: 52)
            .background(Color.white.opacity(0.08), in: Capsule())
            .overlay(Capsule().strokeBorder(Color.white.opacity(0.12), lineWidth: 1))
        #endif
    }
}
