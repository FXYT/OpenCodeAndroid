export const available = false

export async function resolveBinary() {
  throw new Error("Persistent terminals need the opencode-pty daemon, which has no Android build")
}
