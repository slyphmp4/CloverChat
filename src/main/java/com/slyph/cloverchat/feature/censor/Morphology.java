package com.slyph.cloverchat.feature.censor;

import java.util.HashSet;
import java.util.Set;

/** Closed inflection families. Enabling a root never permits an arbitrary substring match. */
final class Morphology {
    private final Set<String> forms = new HashSet<>();

    Morphology(Set<String> lemmas) {
        for (String lemma : words("дурак мудак дебил идиот кретин гандон ублюдок говнюк жополиз пидор пидорас долбоёб долбаёб пиздобол хуесос еблан засранец мерзавец отморозок урод придурок хрен мудозвон")) {
            if (!lemmas.contains(lemma)) continue;
            String stem = lemma;
            if (lemma.endsWith("ок")) stem = lemma.substring(0, lemma.length() - 2) + "к";
            else if (lemma.endsWith("ец")) stem = lemma.substring(0, lemma.length() - 2) + "ц";
            add(stem, "а у ом е ов ам ами ах");
            add(stem, stem.endsWith("к") ? "и" : "ы");
        }
        for (String lemma : words("дура сука сучка стерва падла шлюха жопа пизда залупа манда блядина скотина шалава")) {
            if (!lemmas.contains(lemma)) continue;
            String stem = lemma.substring(0, lemma.length() - 1);
            add(stem, "е у ой ою ам ами ах");
            add(stem, stem.endsWith("к") || stem.endsWith("х") ? "и" : "ы");
        }
        if (lemmas.contains("дурак")) {
            add("дурач", "ок ка ку ком ке ки ков кам ками ках ина ишка");
            add("дурацк", "ий ая ое ие ого ому им ую их ими ом ой");
        }
        if (lemmas.contains("дура")) add("дуроч", "ка ки ку ке кой ек кам ками ках");
        if (lemmas.contains("сука")) add("суч", "ара ары аре ару ий ья ье ьи онок");
        if (lemmas.contains("идиот")) add("идиот", "ка ки ку кой изма изм ский ская ское ские");
        if (lemmas.contains("дебил")) add("дебил", "ка ки ку кой изм ьный ьная ьное ьные");
        if (lemmas.contains("блядь")) add("бляд", "и ей ью ям ях ями ский ская ское ские ина ины юга");
        if (lemmas.contains("блять")) add("блят", "и ью ей ям ях ями");
        if (lemmas.contains("сволочь")) add("сволоч", "и ью ей ам ами ах");
        if (lemmas.contains("мразь")) add("мраз", "и ью ей ям ями ях");
        if (lemmas.contains("пиздец")) add("пизд", "ец еца ецу ца цу цом це ецкий");
        if (lemmas.contains("пизда")) add("пизд", "ёнка ень онька енька атина");
        if (lemmas.contains("хуй")) {
            add("ху", "я ю е ём ем и ёв ев ям ями ях йло йла йли йский йская йские");
            add("хуйн", "я ю и ей ёй е ею ям ями ях");
            add("", "нахуй нахуя похуй нихуя дохуя охуеть охуел охуела охуели ахуел ахуели охуенно");
        }
        if (lemmas.contains("хуйня")) add("хуйн", "ю и ей ёй е ею ям ями ях");
        if (lemmas.contains("херня")) add("херн", "ю и ей ёй е ею ям ями ях");
        if (lemmas.contains("ебать") || lemmas.contains("ёбать")) {
            for (String prefix : words("- за на по вы до про пере разъ подъ отъ въ съ у об при")) {
                String base = (prefix.equals("-") ? "" : prefix) + "еб";
                add(base, "ать ал ала ало али у ёшь ёт ём ёте ут и ите аться ался алась ались ись ётся утся");
                add(base, "авший авшая авшие анный анная анное анные");
            }
            add("ёб", "аный аная аное аные анного аным аных ать нутый нутая нутое нутые");
        }
        if (lemmas.contains("пиздеть")) add("пизд", "ел ела ели ишь ит им ите ят и еж ёж");
        if (lemmas.contains("пиздить")) {
            for (String prefix : words("- с на от за пере")) {
                add((prefix.equals("-") ? "" : prefix) + "пизд", "ить ил ила или ишь ит им ите ят и");
            }
        }
        for (String verb : words("дрочить хуярить")) {
            if (lemmas.contains(verb)) add(verb.substring(0, verb.length() - 3), "ил ила или ишь ит им ите ат и у");
        }
        for (String word : words("idiot moron bastard asshole fucker motherfucker dickhead douchebag jackass scumbag slut whore wanker")) {
            if (lemmas.contains(word)) add(word, word.endsWith("s") ? "es" : "s");
        }
        if (lemmas.contains("fuck")) add("fuck", "s ed ing er ers off up");
        if (lemmas.contains("bitch")) add("bitch", "es ing ed y");
        if (lemmas.contains("shit")) add("shit", "s ting ted ty head heads");
        if (lemmas.contains("piss")) add("piss", "es ed ing");
        forms.removeAll(lemmas);
    }

    private static String[] words(String values) {
        return values.split(" ");
    }

    private void add(String stem, String endings) {
        for (String ending : words(endings)) {
            String form = stem + ending;
            forms.add(form);
            if (form.indexOf('ё') >= 0) forms.add(form.replace('ё', 'е'));
        }
    }

    boolean contains(String word) {
        return forms.contains(word);
    }
}
