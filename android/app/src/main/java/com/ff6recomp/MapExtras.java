package com.ff6recomp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What the ROM's treasure table doesn't list, for the companion map: items buried or in chests
 * that events run, gifts, and choices where taking one loses the other. Checked by hand against
 * the event scripts (rom.bin from main.obb, ff6tools' ff6j-steam definitions) and the dialog they
 * show (FF6.exe): where each is, what it gives, and the switch the script sets once it's taken.
 * Switch numbers are event switches: map switches from 0, NPC switches from 0x300.
 */
final class MapExtras {
    static final int BURIED = 0, CHEST = 1, GIFT = 2, CHOICE = 3, SALE = 4;

    static final class Extra {
        final int map, x, y, kind;
        int item = -1, esper = -1, gp = -1;
        /** A name when it isn't one thing (a choice between two); else the item or esper's. */
        String title;
        String detail;
        /** Event switch set once it's taken; -1: none. */
        int taken = -1;
        /** NPC switch of the person or magicite that gives it: shown only while that's there. */
        int npc = -1;
        /** Event switch it waits for; `before` is the detail until then (null: not shown yet). */
        int needs = -1;
        String before;
        /** Auction prizes: {switch set once won, esper (1) or item (0), id}. */
        int[][] prizes;

        Extra(int map, int x, int y, int kind) {
            this.map = map;
            this.x = x;
            this.y = y;
            this.kind = kind;
        }

        Extra item(int id) {
            item = id;
            return this;
        }

        Extra esper(int id) {
            esper = id;
            return this;
        }

        Extra gp(int n) {
            gp = n;
            return this;
        }

        Extra title(String s) {
            title = s;
            return this;
        }

        Extra detail(String s) {
            detail = s;
            return this;
        }

        Extra taken(int n) {
            taken = n;
            return this;
        }

        Extra npc(int n) {
            npc = n;
            return this;
        }

        Extra needs(int n, String until) {
            needs = n;
            before = until;
            return this;
        }

        Extra prizes(int[]... p) {
            prizes = p;
            return this;
        }

        /** A treasure on the floor (buried, or a chest): counted with the map's chests. */
        boolean treasure() {
            return kind == BURIED || kind == CHEST;
        }

        boolean done(StoryGuide.Switches s) {
            if (prizes != null) {
                for (int[] p : prizes) if (!s.map(p[0])) return false;
                return true;
            }
            return taken >= 0 && s.map(taken);
        }

        /** On the map now: treasures always (gray once taken); the rest while they can be had. */
        boolean shown(StoryGuide.Switches s) {
            if (treasure()) return true;
            if (done(s)) return false;
            if (npc >= 0 && !s.map(0x300 + npc)) return false;
            return needs < 0 || s.map(needs) || before != null;
        }

        /** The detail for now: `before` while its switch isn't set yet. */
        String detail(StoryGuide.Switches s) {
            return Lang.t(needs >= 0 && !s.map(needs) && before != null ? before : detail);
        }
    }

    private static Extra at(int map, int x, int y, int kind) {
        return new Extra(map, x, y, kind);
    }

    private static final String STAIRWAY = Lang.mark("Buried under the big stairway, a soldier lets slip");
    private static final String GUARDED = Lang.mark("A monster jumps out first");

    static final List<Extra> ALL = Arrays.asList(
            // Cave to the Sealed Gate: step on the spot ("There's something buried here...").
            at(384, 75, 28, BURIED).item(174).taken(589).detail(STAIRWAY),
            at(384, 79, 30, BURIED).item(172).taken(590).detail(STAIRWAY),
            at(384, 75, 34, BURIED).item(244).taken(591).detail(STAIRWAY),
            at(384, 71, 26, BURIED).gp(293).taken(592).detail(STAIRWAY),
            // Owzer's Mansion: chests that are people (NPCs); opening one starts a battle first.
            at(207, 73, 50, CHEST).gp(293).taken(601).detail(GUARDED),
            at(207, 75, 49, CHEST).item(232).taken(602).detail(GUARDED),
            at(207, 77, 50, CHEST).item(235).taken(603).detail(GUARDED),
            at(207, 79, 49, CHEST).item(244).taken(604).detail(GUARDED),
            // Returner Hideout: yes to Banon gives the Gauntlet; no first, then the soldier by the
            // treasure gives the Genji Glove. Either sets 23, which ends the other.
            at(108, 14, 49, CHOICE).title(Lang.mark("Gauntlet or Genji Glove")).taken(23)
                    .detail(Lang.mark("Say yes to Banon for the Gauntlet. Say no first, then see the soldier in the treasure room for the Genji Glove. Only one.")),
            at(110, 44, 14, CHOICE).item(209).taken(23)
                    .detail(Lang.mark("If you turned Banon down, this soldier gives you the Genji Glove instead of the Gauntlet.")),
            // Narshe cliffs: Lone Wolf holds a moogle.
            at(23, 9, 15, CHOICE).title(Lang.mark("Gold Hairpin or the moogle")).npc(832)
                    .detail(Lang.mark("Lone Wolf holds a moogle: snatch his treasure for a Gold Hairpin, or save the moogle. Only one.")),
            // Narshe in the World of Ruin: the old weapon smith and the dying man.
            at(24, 43, 50, CHOICE).esper(16).taken(182).npc(941)
                    .detail(Lang.mark("The old weapon smith's gift: keep it as magicite, or have it made into the Ragnarok sword. Only one.")),
            at(30, 87, 45, GIFT).item(102).taken(184).npc(941).detail(Lang.mark("A dying old man's gift")),
            // Mobliz: the wounded soldier thanks you for the letters to Lola.
            at(165, 15, 14, GIFT).item(229).taken(653).npc(851)
                    .needs(648, Lang.mark("Send Lola in Maranda letters in his name, then come back to him"))
                    .detail(Lang.mark("He thanks you for the letters to Lola")),
            at(154, 50, 53, GIFT).esper(24).taken(727).needs(657, null).detail(Lang.mark("The children have it for you")),
            // Zozo: the magicite on the floor after Ramuh.
            at(226, 82, 11, GIFT).esper(3).npc(32).detail(Lang.mark("Lying here: pick it up")),
            at(226, 81, 12, GIFT).esper(17).npc(33).detail(Lang.mark("Lying here: pick it up")),
            at(226, 83, 12, GIFT).esper(8).npc(34).detail(Lang.mark("Lying here: pick it up")),
            // Doma Castle after Cyan's dream; Umaro's cave.
            at(123, 25, 5, GIFT).esper(14).npc(585).detail(Lang.mark("Left behind after Cyan's dream")),
            at(283, 57, 15, GIFT).esper(4).taken(634).detail(Lang.mark("Examine the skull statue")),
            // Tzen: a man sells it.
            at(305, 29, 3, SALE).esper(21).taken(636).npc(870).detail(Lang.mark("A man sells it")),
            at(306, 29, 3, SALE).esper(21).taken(636).npc(870).detail(Lang.mark("A man sells it")),
            // Ancient Castle: Odin's statue, then the queen's tear turns Odin into Raiden.
            at(406, 33, 11, GIFT).esper(11).taken(200).detail(Lang.mark("Examine the statue of Odin")),
            at(408, 52, 41, CHOICE).esper(12).taken(733).needs(200, null)
                    .detail(Lang.mark("The queen's tear turns your Odin into Raiden. You keep only one.")),
            // Jidoor's auction house: the prizes worth having.
            at(200, 19, 24, SALE).title(Lang.mark("Auction house"))
                    .prizes(new int[] {365, 1, 22}, new int[] {364, 1, 18}, new int[] {597, 0, 201}, new int[] {605, 0, 192}));

    static List<Extra> on(int map) {
        List<Extra> out = new ArrayList<>();
        for (Extra e : ALL) if (e.map == map) out.add(e);
        return out;
    }

    private MapExtras() {
    }
}
