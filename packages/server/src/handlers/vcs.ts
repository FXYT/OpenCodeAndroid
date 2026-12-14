import { Vcs } from "@opencode/core/vcs"
import { Project } from "@opencode/core/project"
import { Worktree } from "@opencode/core/worktree"
import { Bus } from "@opencode/core/bus"
import { Plugin } from "@opencode/core/plugin"
import { Location } from "@opencode/core/location"
import { LocationServiceMap } from "@opencode/core/location-services"
import { InvalidRequestError, ServiceUnavailableError } from "@opencode/protocol/errors"
import { VcsInitNotSupportedError } from "@opencode/protocol/groups/vcs"
import { Effect } from "effect"
import { HttpApiBuilder, HttpApiSchema } from "effect/http-api"
import { Api } from "../api"
import { response } from "../location"

export const VcsHandler = HttpApiBuilder.group(Api, "server.vcs", (handlers) =>
  Effect.gen(function* () {
    const project = yield* Project.Service
    const bus = yield* Bus.Service
    const locations = yield* LocationServiceMap.Service
    return handlers
      .handle("vcs.init", (ctx) =>
        Effect.gen(function* () {
          const location = yield* Location.Service
          const directory = location.project.directory
          const providerID = ctx.query.provider ?? "git"
          yield* Plugin.awaitActivation
          const vcs = yield* Vcs.Service
          yield* vcs.initialize(providerID).pipe(
            Effect.catchTag(
              "Vcs.InitializeError",
              (error): Effect.Effect<void, InvalidRequestError | ServiceUnavailableError | VcsInitNotSupportedError> => {
              // ANDROID PORT: "already has version control" is the desired
              // end state, not a failure. The Changes UI offers Create
              // whenever its cached project record lacks vcs, which can
              // disagree with the filesystem (stale record, parent repo,
              // a marker the resolver could not read). Treat conflict as
              // success and fall through to re-resolve below so the record
              // and UI converge instead of contradicting each other.
              if (error.kind === "conflict") return Effect.void
              if (error.kind === "missing")
                return Effect.fail(
                  new InvalidRequestError({ message: "Project directory does not exist", field: "location" }),
                )
              if (error.kind === "unknown")
                return Effect.fail(
                  new InvalidRequestError({
                    message: "Unknown VCS provider",
                    field: "provider",
                  }),
                )
              if (error.kind === "unsupported")
                return Effect.fail(
                  new VcsInitNotSupportedError({
                    providerID,
                    message: "VCS provider does not support initialization",
                  }),
                )
                return Effect.fail(
                  new ServiceUnavailableError({ service: providerID, message: "VCS initialization failed" }),
                )
              },
            ),
          )
          const resolved = yield* project.resolve(directory)
          if (!resolved.vcs)
            return yield* new ServiceUnavailableError({ service: providerID, message: "VCS initialization failed" })
          yield* locations.invalidate(
            Location.Ref.make({ directory: location.directory, workspaceID: location.workspaceID }),
          )
          yield* bus.publish(Worktree.Event.Updated, { projectID: resolved.id })
          return HttpApiSchema.NoContent.make()
        }),
      )
      .handle("vcs.get", () =>
        response(
          Effect.gen(function* () {
            const vcs = yield* Vcs.Service
            return yield* vcs.info()
          }),
        ),
      )
      .handle("vcs.base", () =>
        response(
          Effect.gen(function* () {
            const vcs = yield* Vcs.Service
            return yield* vcs
              .base()
              .pipe(Effect.mapError((error) => new ServiceUnavailableError({ service: "vcs", message: error.message })))
          }),
        ),
      )
      .handle("vcs.status", () =>
        response(
          Effect.gen(function* () {
            const vcs = yield* Vcs.Service
            return yield* vcs.status()
          }),
        ),
      )
      .handle("vcs.branch.list", (ctx) =>
        response(
          Effect.gen(function* () {
            const vcs = yield* Vcs.Service
            return yield* vcs.branches({ search: ctx.query.search, limit: Math.min(ctx.query.limit ?? 50, 100) })
          }),
        ),
      )
      .handle("vcs.diff", (ctx) =>
        response(
          Effect.gen(function* () {
            const vcs = yield* Vcs.Service
            return yield* vcs
              .diff(ctx.query.mode, {
                context: ctx.query.context,
                base: ctx.query.base,
                untracked: ctx.query.untracked,
              })
              .pipe(Effect.mapError((error) => new ServiceUnavailableError({ service: "vcs", message: error.message })))
          }),
        ),
      )
  }),
)
