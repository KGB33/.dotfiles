{ inputs, ... }:
let
  mkPiExtensionRuntime =
    pkgs:
    pkgs.buildNpmPackage {
      pname = "pi-extension-runtime";
      version = "1.0.0";
      src = ./pi;
      npmDepsHash = "sha256-/k99d5g91KZxDxdH5mf/v9xKRDnHz1Fk193octN2PjI=";
      npmInstallFlags = [ "--ignore-scripts" ];
      dontNpmBuild = true;
      nativeBuildInputs = [ pkgs.makeWrapper ];
      installPhase = ''
        runHook preInstall
        mkdir -p "$out/bin" "$out/lib"
        cp -r node_modules "$out/lib/node_modules"
        makeWrapper ${pkgs.nodejs}/bin/node "$out/bin/cherry" \
          --add-flags "$out/lib/node_modules/cherry-cljs/node_cli.js"
        runHook postInstall
      '';
    };
in
{
  flake-file.inputs = {
    llm-agents.url = "github:numtide/llm-agents.nix";
    ponytail = {
      url = "github:DietrichGebert/ponytail";
      flake = false;
    };
  };

  perSystem =
    { pkgs, ... }:
    let
      piExtensionRuntime = mkPiExtensionRuntime pkgs;
    in
    {
      checks.pi-factory-tests =
        pkgs.runCommand "pi-factory-tests"
          {
            nativeBuildInputs = [
              piExtensionRuntime
              pkgs.nodejs
              pkgs.git
            ];
          }
          ''
            mkdir -p pi
            cp ${./pi/factory.cljs} pi/factory.cljs
            cp ${./pi/factory-test.cljs} pi/factory_test.cljs
            mkdir -p node_modules/@earendil-works/pi-coding-agent
            ln -s ${piExtensionRuntime}/lib/node_modules/cherry-cljs node_modules/cherry-cljs
            printf '{"type":"module","exports":"./index.js"}\n' \
              > node_modules/@earendil-works/pi-coding-agent/package.json
            printf '%s\n' \
              'export class BorderedLoader {' \
              '  constructor() { this.controller = new AbortController(); this.signal = this.controller.signal; }' \
              '}' \
              'export const withFileMutationQueue = (_path, fn) => fn();' \
              > node_modules/@earendil-works/pi-coding-agent/index.js
            printf '{:paths ["."]}\n' > cherry.edn
            cherry compile pi/factory.cljs pi/factory_test.cljs
            node --test pi/factory_test.mjs
            touch "$out"
          '';

      checks.pi-agent-status-tests =
        pkgs.runCommand "pi-agent-status-tests"
          {
            nativeBuildInputs = [
              piExtensionRuntime
              pkgs.nodejs
            ];
          }
          ''
            mkdir -p pi/extensions
            cp ${./pi/agent-status-test.cljs} pi/extensions/agent_status_test.cljs
            cp ${./pi/agent-status.cljs} pi/extensions/agent_status.cljs
            ln -s ${piExtensionRuntime}/lib/node_modules node_modules
            printf '{:paths ["."]}\n' > cherry.edn
            cherry compile pi/extensions/agent_status.cljs pi/extensions/agent_status_test.cljs
            node pi/extensions/agent_status_test.mjs
            touch "$out"
          '';

      checks.pi-ask-user-tests =
        pkgs.runCommand "pi-ask-user-tests"
          {
            nativeBuildInputs = [
              piExtensionRuntime
              pkgs.nodejs
            ];
          }
          ''
            mkdir -p pi node_modules/@earendil-works node_modules/typebox
            cp ${./pi/ask-user.cljs} pi/ask_user.cljs
            cp ${./pi/ask-user-test.cljs} pi/ask_user_test.cljs
            ln -s ${piExtensionRuntime}/lib/node_modules/cherry-cljs node_modules/cherry-cljs

            for package in pi-ai pi-coding-agent pi-tui; do
              mkdir -p "node_modules/@earendil-works/$package"
              printf '{"type":"module","exports":"./index.js"}\n' \
                > "node_modules/@earendil-works/$package/package.json"
            done
            printf '%s\n' \
              'export const StringEnum = (values) => values;' \
              > node_modules/@earendil-works/pi-ai/index.js
            printf '%s\n' \
              'export class CustomEditor {}' \
              'export class ExtensionEditorComponent {' \
              '  static externalEditorCalls = 0;' \
              '  constructor(_tui, _keybindings, _title, prefill, onSubmit, onCancel) {' \
              '    this.text = prefill ?? ""; this.onSubmit = onSubmit; this.onCancel = onCancel;' \
              '  }' \
              '  handleInput(data) {' \
              '    if (data === "ctrl+g") ExtensionEditorComponent.externalEditorCalls++;' \
              '    else if (data === "enter") this.onSubmit(this.text);' \
              '    else if (data === "escape") this.onCancel();' \
              '    else this.text += data;' \
              '  }' \
              '  render() { return [this.text]; }' \
              '  invalidate() {}' \
              '}' \
              'export const keyHint = () => "";' \
              > node_modules/@earendil-works/pi-coding-agent/index.js
            printf '%s\n' \
              'export class Text {}' \
              'export const matchesKey = (data, key) => data === key;' \
              'export const visibleWidth = (text) => text.length;' \
              'export const wrapTextWithAnsi = (text) => [text];' \
              > node_modules/@earendil-works/pi-tui/index.js
            printf '{"type":"module","exports":"./index.js"}\n' \
              > node_modules/typebox/package.json
            printf '%s\n' \
              'const passthrough = (...args) => args[0] ?? {};' \
              'export const Type = { Object: passthrough, String: passthrough, Optional: passthrough, Array: passthrough, Boolean: passthrough };' \
              > node_modules/typebox/index.js

            printf '{:paths ["."]}\n' > cherry.edn
            cherry compile pi/ask_user.cljs pi/ask_user_test.cljs
            node pi/ask_user_test.mjs
            touch "$out"
          '';
    };

  apps.pi.homeManager =
    {
      config,
      pkgs,
      ...
    }:
    let
      piPackage = inputs.llm-agents.packages.${pkgs.stdenv.hostPlatform.system}.pi;

      piExtensionRuntime = mkPiExtensionRuntime pkgs;
      cherryPackage = "${piExtensionRuntime}/lib/node_modules/cherry-cljs";
      cherryCompiler = pkgs.writeText "compile-cherry-extension.mjs" ''
        import { readFile, writeFile } from "node:fs/promises";
        import { compileString } from "${cherryPackage}/lib/compiler.node.js";

        const [sourcePath, outputPath] = process.argv.slice(2);
        const source = await readFile(sourcePath, "utf8");
        const result = await compileString(source, {});

        if (!result.exports.includes("export default")) {
          throw new Error(`Pi extension ''${sourcePath} does not export a default function`);
        }

        await writeFile(outputPath, result.javascript);
      '';
      compileClojureScript =
        name: source:
        let
          extension = pkgs.runCommand name { nativeBuildInputs = [ pkgs.nodejs ]; } ''
            # Pi resolves symlinks before loading, so dependencies must live beside the store file.
            mkdir -p "$out"
            ln -s ${piExtensionRuntime}/lib/node_modules "$out/node_modules"
            node ${cherryCompiler} ${source} "$out/index.js"

            # --help loads extensions but exits successfully even on load errors.
            export HOME="$TMPDIR/home"
            export PI_CODING_AGENT_DIR="$HOME/.pi/agent"
            mkdir -p "$PI_CODING_AGENT_DIR"
            ${piPackage}/bin/pi --offline -ne -e "$out/index.js" --help > load.log 2>&1
            if grep 'Failed to load extension' load.log; then
              exit 1
            fi
          '';
        in
        "${extension}/index.js";
      piWorkflowPackage = pkgs.runCommand "pi-workflow-package" { } ''
        mkdir -p "$out"
        cp -r ${./pi/vibes/skills} "$out/skills"
      '';

      colors = config.lib.stylix.colors.withHashtag;
      piTheme = {
        "$schema" =
          "https://raw.githubusercontent.com/earendil-works/pi/main/packages/coding-agent/src/modes/interactive/theme/theme-schema.json";
        name = "stylix";
        vars = {
          inherit (colors)
            base00
            base01
            base02
            base03
            base04
            base05
            base06
            base07
            base08
            base09
            base0A
            base0B
            base0C
            base0D
            base0E
            base0F
            ;
        };
        colors = {
          accent = "base0D";
          border = "base04";
          borderAccent = "base0D";
          borderMuted = "base02";
          success = "base0B";
          error = "base08";
          warning = "base0A";
          muted = "base04";
          dim = "base03";
          text = "base05";
          thinkingText = "base04";

          selectedBg = "base02";
          scrollbarThumb = "base03";
          userMessageBg = "base01";
          userMessageText = "base05";
          customMessageBg = "base01";
          customMessageText = "base05";
          customMessageLabel = "base0D";
          toolPendingBg = "base01";
          toolSuccessBg = "base01";
          toolErrorBg = "base01";
          toolTitle = "base0D";
          toolOutput = "base05";

          mdHeading = "base09";
          mdLink = "base0D";
          mdLinkUrl = "base04";
          mdCode = "base0C";
          mdCodeBlock = "base05";
          mdCodeBlockBorder = "base03";
          mdQuote = "base04";
          mdQuoteBorder = "base03";
          mdHr = "base03";
          mdListBullet = "base0C";

          toolDiffAdded = "base0B";
          toolDiffRemoved = "base08";
          toolDiffContext = "base04";

          syntaxComment = "base03";
          syntaxKeyword = "base0E";
          syntaxFunction = "base0D";
          syntaxVariable = "base08";
          syntaxString = "base0B";
          syntaxNumber = "base09";
          syntaxType = "base0A";
          syntaxOperator = "base05";
          syntaxPunctuation = "base04";

          thinkingOff = "base03";
          thinkingMinimal = "base04";
          thinkingLow = "base0D";
          thinkingMedium = "base0C";
          thinkingHigh = "base0E";
          thinkingXhigh = "base08";
          thinkingMax = "base09";
          bashMode = "base0A";
        };
        export = {
          pageBg = colors.base00;
          cardBg = colors.base01;
          infoBg = colors.base02;
        };
      };
      piConfigDir = config.programs.pi-coding-agent.configDir;
    in
    {
      home.packages = [ piExtensionRuntime ];

      programs.pi-coding-agent = {
        enable = true;
        package = piPackage;
        extraPackages = [ pkgs.atuin ];
        context = ./pi/AGENTS.md;
        settings = {
          defaultProvider = "openai";
          defaultModel = "gpt-6.1-sol";
          defaultThinkingLevel = "high";
          theme = "stylix";
          skills = [
            "${inputs.ponytail}/skills"
            "${inputs.hunk}/.agents/skills/hunk-review"
          ];
          packages = [
            "${piWorkflowPackage}"
            "npm:pi-subagents"
            "npm:pi-web-access"
          ];
          lastChangelogVersion = piPackage.version;
        };
      };

      home.file = {
        "${piConfigDir}/settings.json".force = true;
        "${piConfigDir}/themes/stylix.json" = {
          force = true;
          text = builtins.toJSON piTheme;
        };
        # Cherry output is JavaScript, not TypeScript. Giving it a .ts suffix
        # makes jiti's TypeScript parser reject valid generated JavaScript.
        "${piConfigDir}/extensions/atuin.js" = {
          force = true;
          source = compileClojureScript "pi-atuin-extension" ./pi/atuin.cljs;
        };
        "${piConfigDir}/extensions/ask-user.js" = {
          force = true;
          source = compileClojureScript "pi-ask-user-extension" ./pi/ask-user.cljs;
        };
        "${piConfigDir}/extensions/otel.js" = {
          force = true;
          source = compileClojureScript "pi-otel-extension" ./pi/otel.cljs;
        };
        "${piConfigDir}/extensions/factory.js" = {
          force = true;
          source = compileClojureScript "pi-factory-extension" ./pi/factory.cljs;
        };
        "${piConfigDir}/extensions/agent-status.js" = {
          force = true;
          source = compileClojureScript "pi-agent-status-extension" ./pi/agent-status.cljs;
        };
      };
    };
}
