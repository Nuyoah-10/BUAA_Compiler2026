//判断基本类型
package frontend.semantic;
public enum ValueType {
    INT("Int"),
    CHAR("Char"),
    INT_ARRAY("IntArray"),
    CHAR_ARRAY("CharArray"),
    VOID("Void"),
    ERROR("Error");

    private final String name;

    ValueType(String name) {
        this.name = name;
    }

    public String getName(){
        return name;
    }

    public boolean isBase() {
        return ((this == INT) || (this == CHAR));
    }

    public boolean isArray() {
        return ((this == INT_ARRAY) || (this == CHAR_ARRAY));
    }

    public ValueType toArray() {
        return ((this == INT) ? INT_ARRAY : CHAR_ARRAY);
    }

    public ValueType getElement() {
        return ((this == INT_ARRAY) ? INT : CHAR);
    }

}