package uz.sergelitim.analytics.util;

import org.apache.commons.text.similarity.LevenshteinDistance;
import uz.sergelitim.analytics.model.SchoolClass;
import uz.sergelitim.analytics.model.Student;

import java.util.List;
import java.util.Locale;

public class FuzzyMatcher {

    private static final LevenshteinDistance LEVENSHTEIN = new LevenshteinDistance();

    /**
     * Normalizes text: trims, lowercases, replaces cyrillic lookalikes with latin, removes extra symbols.
     */
    public static String normalize(String input) {
        if (input == null) return "";
        String s = input.trim().toLowerCase(Locale.ROOT);
        s = s.replace('а', 'a')
             .replace('б', 'b')
             .replace('в', 'v')
             .replace('г', 'g')
             .replace('д', 'd')
             .replace('е', 'e')
             .replace('с', 's')
             .replace('х', 'x')
             .replace('о', 'o')
             .replace('р', 'r')
             .replace('к', 'k')
             .replace('м', 'm')
             .replace('т', 't')
             .replace('у', 'u')
             .replace("‘", "'")
             .replace("’", "'")
             .replace("`", "'");
        return s;
    }

    /**
     * Resolves class from user input (e.g. "9-Б", "9b", "9-02-a", "11-г", "7 v", "10 04 e").
     */
    public static SchoolClass matchClass(String rawInput, List<SchoolClass> classes) {
        if (rawInput == null || rawInput.isBlank() || classes == null || classes.isEmpty()) {
            return null;
        }

        String norm = normalize(rawInput).replaceAll("[^a-z0-9]", "");

        // 1. Exact match against code without symbols (e.g. 902a -> 9-02-A)
        for (SchoolClass sc : classes) {
            String cCode = normalize(sc.getCode()).replaceAll("[^a-z0-9]", "");
            if (cCode.equals(norm)) return sc;
        }

        // 2. Exact match against legacyCode without symbols (e.g. 9b -> 9-B)
        for (SchoolClass sc : classes) {
            String legCode = normalize(sc.getLegacyCode()).replaceAll("[^a-z0-9]", "");
            if (legCode.equals(norm)) return sc;
        }

        // 3. Match grade and letter / number
        // e.g. input "9 2" or "9 b" -> grade 9, 2nd class
        // Extract leading digits (grade)
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d+)(.*)$").matcher(norm);
        if (m.find()) {
            int grade;
            try {
                grade = Integer.parseInt(m.group(1));
            } catch (NumberFormatException e) {
                return null;
            }
            String rest = m.group(2).trim();

            List<SchoolClass> gradeClasses = classes.stream()
                    .filter(c -> c.getGrade() == grade)
                    .toList();

            if (!gradeClasses.isEmpty()) {
                if (rest.isEmpty() && gradeClasses.size() == 1) {
                    return gradeClasses.get(0);
                }

                // If rest is a letter: a=1, b=2, v=3, g=4, d=5, e=6
                int letterIndex = -1;
                if (rest.equals("a") || rest.equals("1") || rest.equals("01")) letterIndex = 0;
                else if (rest.equals("b") || rest.equals("2") || rest.equals("02")) letterIndex = 1;
                else if (rest.equals("v") || rest.equals("3") || rest.equals("03")) letterIndex = 2;
                else if (rest.equals("g") || rest.equals("4") || rest.equals("04")) letterIndex = 3;
                else if (rest.equals("d") || rest.equals("5") || rest.equals("05")) letterIndex = 4;
                else if (rest.equals("e") || rest.equals("6") || rest.equals("06")) letterIndex = 5;

                if (letterIndex >= 0 && letterIndex < gradeClasses.size()) {
                    return gradeClasses.get(letterIndex);
                }

                // Or if rest ends with letter, search in gradeClasses
                for (SchoolClass sc : gradeClasses) {
                    String scNorm = normalize(sc.getLegacyCode()).replaceAll("[^a-z0-9]", "");
                    if (scNorm.endsWith(rest)) return sc;
                }
            }
        }

        // 4. Closest Levenshtein distance (only if input contains a digit like a grade number)
        if (!norm.matches(".*\\d.*")) {
            return null;
        }
        SchoolClass bestMatch = null;
        int minDistance = Integer.MAX_VALUE;
        for (SchoolClass sc : classes) {
            int d1 = LEVENSHTEIN.apply(norm, normalize(sc.getCode()).replaceAll("[^a-z0-9]", ""));
            int d2 = LEVENSHTEIN.apply(norm, normalize(sc.getLegacyCode()).replaceAll("[^a-z0-9]", ""));
            int d = Math.min(d1, d2);
            if (d < minDistance) {
                minDistance = d;
                bestMatch = sc;
            }
        }

        int maxAllowed = norm.length() <= 3 ? 1 : 2;
        if (minDistance <= maxAllowed) {
            return bestMatch;
        }

        return null;
    }

    /**
     * Resolves student from user input with typo forgiveness (Levenshtein distance & word inclusion).
     */
    public static Student matchStudent(String rawInput, List<Student> students) {
        if (rawInput == null || rawInput.isBlank() || students == null || students.isEmpty()) {
            return null;
        }

        String targetNorm = normalize(rawInput).replaceAll("[^a-z0-9]", " ").replaceAll("\\s+", " ").trim();
        if (targetNorm.length() < 2) {
            return null;
        }

        // 1. Direct exact match or strong containment
        for (Student s : students) {
            String sNorm = normalize(s.getFullName()).replaceAll("[^a-z0-9]", " ").replaceAll("\\s+", " ").trim();
            if (sNorm.isEmpty()) continue;
            if (sNorm.equalsIgnoreCase(targetNorm)) {
                return s;
            }
            if (targetNorm.length() >= 5 && (sNorm.contains(targetNorm) || targetNorm.contains(sNorm))) {
                return s;
            }
        }

        // 2. Word-level token match (whole words or word prefixes >= 3 chars so "ali" won't match "malika")
        String[] targetTokens = targetNorm.split("\\s+");
        for (Student s : students) {
            String sNorm = normalize(s.getFullName()).replaceAll("[^a-z0-9]", " ").replaceAll("\\s+", " ").trim();
            String[] sWords = sNorm.split("\\s+");
            int matchedTokens = 0;
            for (String t : targetTokens) {
                if (t.length() < 3) continue;
                for (String sw : sWords) {
                    if (sw.equals(t) || (t.length() >= 4 && sw.startsWith(t))) {
                        matchedTokens++;
                        break;
                    }
                }
            }
            if (matchedTokens >= 2 || (targetTokens.length == 1 && targetTokens[0].length() >= 4 && matchedTokens == 1)) {
                return s;
            }
        }

        // 3. Levenshtein distance
        Student bestStudent = null;
        int minDistance = Integer.MAX_VALUE;
        String cleanTarget = targetNorm.replaceAll("\\s+", "");

        for (Student s : students) {
            String sNorm = normalize(s.getFullName()).replaceAll("[^a-z0-9]", "");
            if (sNorm.isEmpty()) continue;
            int dist = LEVENSHTEIN.apply(cleanTarget, sNorm);
            if (dist < minDistance) {
                minDistance = dist;
                bestStudent = s;
            }
        }

        // Allow up to ~25% typo tolerance
        if (bestStudent != null && minDistance <= Math.max(2, cleanTarget.length() / 4)) {
            return bestStudent;
        }

        return null;
    }

    /**
     * Normalizes certificate category.
     */
    public static String matchCategory(String rawInput) {
        if (rawInput == null) return "BOSHQA";
        String n = normalize(rawInput);
        if (n.contains("ielts")) return "IELTS";
        if (n.contains("cefr") || n.contains("dtm") || n.contains("milliy")) return "CEFR";
        if (n.matches(".*\\b(sat|act)\\b.*")) return "SAT";
        if (n.matches(".*\\b(it|python|code|coding|dastur|dasturlash|frontend|backend|cyber|cs50)\\b.*")) return "IT";
        if (n.contains("olimp") || n.contains("olympiad")) return "OLIMPIADA";
        if (n.matches(".*\\b(fan|matematika|fizika|kimyo|biologiya)\\b.*")) return "FAN";
        return "BOSHQA";
    }
}
