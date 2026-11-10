{ inputs, lib, ... }:
{
  flake-file.inputs = {
    # Opt into v2 beta
    blink-cmp = {
      url = "github:saghen/blink.cmp";
    };
  };

  apps.nvim.homeManager =
    { pkgs, ... }:
    let

      dang = pkgs.buildGoModule {
        pname = "dang";
        version = "00dc3801";

        src = pkgs.fetchFromGitHub {
          owner = "vito";
          repo = "dang";
          rev = "00dc3801b40963aedc3439ba8d636600f0873987";
          hash = "sha256-5FNp7imzcEnqrx+Fo7D5GzlJzCcHmXsiLIcgXdahAv8=";
        };
        proxyVendor = true;
        vendorHash = "sha256-mFzpZ5mxo1mkUsU7rFkT2u6KI7GQS9cE6lRYH3q5KGI=";
        subPackages = [ "cmd/dang" ];
        doCheck = false;
        meta.mainProgram = "dang";
      };

      dang-nvim = pkgs.vimUtils.buildVimPlugin {
        pname = "dang.nvim";
        version = "a65213d";
        src = pkgs.fetchFromGitHub {
          owner = "vito";
          repo = "dang.nvim";
          rev = "a65213d599cd7646206c3d2e52797d5f4329db04";
          hash = "sha256-FEou+bpr2aqys8z1Q6gBACmkpsohIZQB6SoF4lUNk2Q=";
        };
      };

      dang-grammar = pkgs.tree-sitter.buildGrammar {
        language = "dang";
        version = dang.version;
        src = dang.src;
        location = "treesitter";
        postPatch = ''
          rm -rf queries
        '';
      };

      dang-parser = (pkgs.neovimUtils.grammarToPlugin dang-grammar).overrideAttrs {
        installQueries = false;
      };
      compileFennel =
        name: src:
        pkgs.runCommand name
          {
            fnlSrc = src;
          }
          ''
            ${pkgs.luaPackages.fennel}/bin/fennel --compile - <<< "$fnlSrc" > "$out"
          '';

    in
    {
      xdg.configFile."nvim/lua/options.lua".source = compileFennel "nvim-options" (
        builtins.readFile ./nvim/options.fnl
      );
      xdg.dataFile."fennel-ls/docsets/nvim.lua".source = pkgs.fetchurl {
        url = "https://git.sr.ht/~micampe/fennel-ls-nvim-docs/blob/main/nvim.lua";
        hash = "sha256-ef9lDSKhECCE+GWqqxRsv43AtzoGzU67CCMed3EoS4A=";
      };
      home.packages = [ dang ];
      programs.neovim = {
        extraPackages = with pkgs; [
          clojure-lsp
          codebook
          dang
          fennel-ls
          harper
          nixd
          psysh
          ruff
          rust-analyzer
          typescript
          ty
          # Conjure REPL for both JavaScript and TypeScript.
          (pkgs.writeShellScriptBin "conjure-ts-repl" ''
            export TERM=dumb
            export NO_COLOR=1
            exec ${pkgs.deno}/bin/deno repl
          '')
        ];
        enable = true;
        defaultEditor = true;
        initLua =
          # lua
          ''
            	  require("options")
          '';
        plugins =
          let
            blink' = inputs.blink-cmp.packages."${pkgs.system}".blink-cmp;
            ts-grammars =
              pkgs.vimPlugins.nvim-treesitter-parsers
              |> lib.filterAttrs (name: value: lib.isDerivation value)
              |> lib.attrValues;
            ts-queries = map (p: p.associatedQuery) ts-grammars;
          in
          with pkgs.vimPlugins;
          [
            mini-icons
            nvim-web-devicons
            which-key-nvim

            {
              plugin = conjure;
              type = "fennel";
              config = builtins.readFile ./nvim/plugins/conjure.fnl;
            }
            vim-sexp
            vim-sexp-mappings-for-regular-people

            hotpot-nvim

            nui-nvim
            {
              plugin = blink';
              type = "fennel";
              config = builtins.readFile ./nvim/plugins/blink.fnl;
            }
            {
              plugin = nvim-lspconfig;
              type = "fennel";
              config = builtins.readFile ./nvim/plugins/lsp.fnl;
            }
            {
              plugin = telescope-nvim;
              type = "fennel";
              config = builtins.readFile ./nvim/plugins/telescope.fnl;
            }
            {
              plugin = orgmode;
              type = "fennel";
              config = builtins.readFile ./nvim/plugins/orgmode.fnl;
            }
            {
              plugin = dang-nvim;
              type = "fennel";
              config = ''
                ((. (require :dang) :setup))
              '';
            }
          ]
          ++ ts-queries
          ++ ts-grammars
          ++ [ dang-parser ];
      };
    };
}
