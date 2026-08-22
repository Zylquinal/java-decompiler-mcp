package com.zylquinal.decompiler.host;

import org.objectweb.asm.Type;

public final class MethodSourceExtractor {
    private MethodSourceExtractor() {
    }

    public static String extract(String source, ClassFileInspector.ClassInfo classInfo,
                                 ClassFileInspector.MethodInfo method) {
        if (method.name().equals("<clinit>")) {
            throw new ValidationException("METHOD_SOURCE_NOT_FOUND", "the selected method has no Java method body");
        }

        String masked = mask(source);
        int[] braceDepths = braceDepths(masked);
        int expectedParameters = Type.getArgumentTypes(method.descriptor()).length;
        String sourceName = method.constructor() ? simpleName(classInfo.internalName()) : method.name();
        String selectedBody = null;
        int selectedDepth = Integer.MAX_VALUE;
        int searchFrom = 0;
        while (searchFrom < masked.length()) {
            int nameStart = masked.indexOf(sourceName, searchFrom);
            if (nameStart < 0) {
                break;
            }
            searchFrom = nameStart + sourceName.length();
            if (!isIdentifierBoundary(masked, nameStart - 1) || !isIdentifierBoundary(masked, searchFrom)) {
                continue;
            }

            int openParenthesis = skipWhitespace(masked, searchFrom);
            if (openParenthesis >= masked.length() || masked.charAt(openParenthesis) != '(') {
                continue;
            }
            int closeParenthesis = matching(masked, openParenthesis, '(', ')');
            if (closeParenthesis < 0 || parameterCount(masked, openParenthesis + 1, closeParenthesis) != expectedParameters) {
                continue;
            }

            int declarationEnd = closeParenthesis + 1;
            while (declarationEnd < masked.length()) {
                char value = masked.charAt(declarationEnd);
                if (value == '{' || value == ';') {
                    break;
                }
                declarationEnd++;
            }
            if (declarationEnd >= masked.length() || masked.charAt(declarationEnd) != '{') {
                continue;
            }

            int closeBrace = matching(masked, declarationEnd, '{', '}');
            if (closeBrace < 0) {
                throw new ValidationException("INVALID_DECOMPILED_SOURCE", "method source has unbalanced braces");
            }
            int candidateDepth = braceDepths[nameStart];
            if (candidateDepth < selectedDepth) {
                selectedDepth = candidateDepth;
                selectedBody = source.substring(declarationEnd + 1, closeBrace).strip();
            }
        }

        if (selectedBody != null) {
            return selectedBody;
        }

        throw new ValidationException("METHOD_SOURCE_NOT_FOUND",
                "decompiled source did not contain the selected method " + method.name());
    }

    private static String simpleName(String internalName) {
        String name = internalName.substring(internalName.lastIndexOf('/') + 1);
        int nestedSeparator = name.lastIndexOf('$');
        return nestedSeparator >= 0 ? name.substring(nestedSeparator + 1) : name;
    }

    private static int parameterCount(String source, int start, int end) {
        if (start >= end || source.substring(start, end).isBlank()) {
            return 0;
        }
        int depth = 0;
        int count = 1;
        for (int index = start; index < end; index++) {
            char value = source.charAt(index);
            if (value == '<' || value == '(' || value == '[') {
                depth++;
            }
            else if (value == '>' || value == ')' || value == ']') {
                depth--;
            }
            else if (value == ',' && depth == 0) {
                count++;
            }
        }
        return count;
    }

    private static int matching(String source, int start, char opening, char closing) {
        int depth = 0;
        for (int index = start; index < source.length(); index++) {
            char value = source.charAt(index);
            if (value == opening) {
                depth++;
            }
            else if (value == closing && --depth == 0) {
                return index;
            }
        }
        return -1;
    }

    private static int skipWhitespace(String source, int index) {
        while (index < source.length() && Character.isWhitespace(source.charAt(index))) {
            index++;
        }
        return index;
    }

    private static boolean isIdentifierBoundary(String source, int index) {
        return index < 0 || index >= source.length() || !Character.isJavaIdentifierPart(source.charAt(index));
    }

    private static int[] braceDepths(String source) {
        int[] depths = new int[source.length()];
        int depth = 0;
        for (int index = 0; index < source.length(); index++) {
            depths[index] = depth;
            if (source.charAt(index) == '{') {
                depth++;
            }
            else if (source.charAt(index) == '}') {
                depth = Math.max(0, depth - 1);
            }
        }
        return depths;
    }

    private static String mask(String source) {
        StringBuilder masked = new StringBuilder(source);
        int index = 0;
        while (index < source.length()) {
            char value = source.charAt(index);
            if (value == '/' && index + 1 < source.length() && source.charAt(index + 1) == '/') {
                masked.setCharAt(index++, ' ');
                masked.setCharAt(index++, ' ');
                while (index < source.length() && source.charAt(index) != '\n') {
                    masked.setCharAt(index++, ' ');
                }
            }
            else if (value == '/' && index + 1 < source.length() && source.charAt(index + 1) == '*') {
                masked.setCharAt(index++, ' ');
                masked.setCharAt(index++, ' ');
                while (index + 1 < source.length()
                        && !(source.charAt(index) == '*' && source.charAt(index + 1) == '/')) {
                    if (source.charAt(index) != '\n' && source.charAt(index) != '\r') {
                        masked.setCharAt(index, ' ');
                    }
                    index++;
                }
                if (index + 1 < source.length()) {
                    masked.setCharAt(index++, ' ');
                    masked.setCharAt(index++, ' ');
                }
            }
            else if (value == '"' && index + 2 < source.length()
                    && source.charAt(index + 1) == '"' && source.charAt(index + 2) == '"') {
                masked.setCharAt(index++, ' ');
                masked.setCharAt(index++, ' ');
                masked.setCharAt(index++, ' ');
                while (index + 2 < source.length()
                        && !(source.charAt(index) == '"' && source.charAt(index + 1) == '"'
                        && source.charAt(index + 2) == '"')) {
                    if (source.charAt(index) != '\n' && source.charAt(index) != '\r') {
                        masked.setCharAt(index, ' ');
                    }
                    index++;
                }
                if (index + 2 < source.length()) {
                    masked.setCharAt(index++, ' ');
                    masked.setCharAt(index++, ' ');
                    masked.setCharAt(index++, ' ');
                }
            }
            else if (value == '"' || value == '\'') {
                char quote = value;
                masked.setCharAt(index++, ' ');
                while (index < source.length()) {
                    char stringValue = source.charAt(index);
                    if (stringValue == '\\' && index + 1 < source.length()) {
                        masked.setCharAt(index++, ' ');
                        if (source.charAt(index) != '\n' && source.charAt(index) != '\r') {
                            masked.setCharAt(index, ' ');
                        }
                        index++;
                    }
                    else {
                        if (stringValue == quote) {
                            masked.setCharAt(index++, ' ');
                            break;
                        }
                        if (stringValue != '\n' && stringValue != '\r') {
                            masked.setCharAt(index, ' ');
                        }
                        index++;
                    }
                }
            }
            else {
                index++;
            }
        }
        return masked.toString();
    }
}
