{ den, ... }:
{

  apps.steam.nixos =
    { pkgs, ... }:
    {
      den.unfree.predicates = [
        "steam"
        "steam-unwrapped"
      ];
      programs.steam = {
        enable = true;
        extest.enable = true;
        extraPackages = [ pkgs.hidapi ];
      };
      programs.gamemode.enable = true;
    };

  apps.bottles.homeManager =
    { pkgs, ... }:
    {
      home.packages = [ pkgs.bottles ];
      den.unfree.predicates = [
        "lsfg-vk"
      ];
    };

  apps.ffxiv.homeManager =
    { pkgs, ... }:
    {
      den.unfree.predicates = [
        "steam-unwrapped" # Via xivlauncher
        "archon-lite"
        "discord-canary"
        "discord-canary-unwrapped"
        "spotify"
      ];
      home.packages = with pkgs; [
        (discord-canary.override {
          unwrappedDiscord = pkgs.discord-canary.unwrappedDiscord.overrideAttrs (old: {
            nativeBuildInputs = old.nativeBuildInputs ++ [ pkgs.jq ];
            postInstall = (old.postInstall or "") + ''
              for app in $out/opt/*/; do
                jq --arg root "''${app}modules" '. + { disableUpdater: true, localModulesRoot: $root }' \
                  "$app/resources/build_info.json" > build_info.json
                install -m444 build_info.json "$app/resources/build_info.json"
              done
            '';
          });
        })
        spotify
        xivlauncher
        archon-lite
        prismlauncher
      ];
    };

}
