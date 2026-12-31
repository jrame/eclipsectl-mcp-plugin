"""Generates the evaluation project: plain Java, no dependency, deterministic."""
from pathlib import Path

MODULES = 12
AREAS = 24
REPORTS_PER_AREA = 10


def write(root: Path, name: str, text: str) -> None:
    path = root / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="\n")


def sources(errors: bool = False) -> dict[str, str]:
    """Several unrelated methods are called `compute`, so a textual rename or search gives wrong results."""
    files = {
        "shop/Pricing.java": """package shop;

public interface Pricing {
    /** Total in cents. */
    long compute(Order order);
}
""",
        "shop/OrderService.java": """package shop;

public class OrderService implements Pricing {
    @Override
    public long compute(Order order) {
        return order.lines().stream().mapToLong(line -> line.quantity() * line.price()).sum();
    }

    /** Same name, other parameters: not part of Pricing. */
    public long compute(long amount, int percent) {
        return amount * percent / 100;
    }

    public static OrderService create() {
        return new OrderService();
    }
}
""",
        "shop/Order.java": """package shop;

import java.util.List;

public record Order(List<Line> lines) {
    public record Line(int quantity, long price) {}
}
""",
        "shop/Checksum.java": """package shop;

public class Checksum {
    public long compute(Order order) {
        return order.lines().hashCode();
    }

    public static Checksum create() {
        return new Checksum();
    }
}
""",
        "shop/Services.java": """package shop;

public final class Services {
    private Services() {}

    public static Pricing pricing() {
        return OrderService.create();
    }

    public static Checksum checksum() {
        return Checksum.create();
    }
}
""",
    }
    for i in range(MODULES):
        # The receiver is often a `var` or a call chain, so its type is not visible on the line that calls compute.
        body = [
            "var service = Services.pricing();\n        return service.compute(order);",
            "var service = Services.checksum();\n        return service.compute(order);",
            "return Services.pricing().compute(order);",
            "java.util.function.ToLongFunction<Order> f = Services.checksum()::compute;\n        return f.applyAsLong(order);",
            "java.util.function.ToLongFunction<Order> f = Services.pricing()::compute;\n        return f.applyAsLong(order);",
            "return OrderService.create().compute(100L, 20);",
        ][i % 6]
        files[f"shop/reports/Report{i:02}.java"] = f"""package shop.reports;

import shop.*;

public class Report{i:02} {{
    public long value(Order order) {{
        {body}
    }}

    public String label() {{
        return "compute {i}";
    }}
}}
"""
    calls = "\n".join(f'        System.out.println("R{i:02} " + new shop.reports.Report{i:02}().value(order));'
                      for i in range(MODULES) if i % 6 not in (1, 3))
    files["shop/Main.java"] = f"""package shop;

import java.util.List;

public class Main {{
    public static void main(String[] args) {{
        Order order = new Order(List.of(new Order.Line(2, 150), new Order.Line(1, 700)));
{calls}
    }}
}}
"""
    if errors:
        r = files
        r["shop/reports/Report02.java"] = r["shop/reports/Report02.java"].replace("compute(order);", "compute(order, 1);")
        r["shop/reports/Report05.java"] = r["shop/reports/Report05.java"].replace("compute(100L, 20)", "compute(\"100\", 20)")
        r["shop/reports/Report08.java"] = r["shop/reports/Report08.java"].replace("import shop.*;", "import shop.Order;")
        r["shop/Services.java"] = r["shop/Services.java"].replace("public static Checksum", "public static OrderService")
    return files


def _large_use(area: int, position: int) -> str | None:
    """What a class of the large project does: 'pricing', 'checksum', 'overload', or None when it never calls compute."""
    if position % 5 not in (1, 3):
        return None
    if (area + position) % 7 == 0:
        return "overload"
    return "pricing" if (area * 3 + position) % 4 == 0 or (area + position) % 5 == 0 else "checksum"


def large_sources() -> dict[str, str]:
    """The same three `compute` methods in 270 files. Each area has its own accessors, whose names do not tell the type,
    so finding what a call refers to means following the types, as in a real application."""
    files = {path: text for path, text in sources().items() if not path.startswith("shop/reports/") and path != "shop/Main.java"}
    calls = []
    for area in range(AREAS):
        # In half of the areas `primary` is the checksum and `secondary` the pricing.
        swapped = area % 4 in (1, 2)
        types = ("Checksum", "Pricing") if swapped else ("Pricing", "Checksum")
        package = f"shop.area{area:02}"
        files[f"shop/area{area:02}/Area{area:02}.java"] = f"""package {package};

import shop.*;

final class Area{area:02} {{
    private Area{area:02}() {{}}

    static {types[0]} primary() {{
        return Services.{types[0].lower()}();
    }}

    static {types[1]} secondary() {{
        return Services.{types[1].lower()}();
    }}

    static OrderService rates() {{
        return OrderService.create();
    }}
}}
"""
        for position in range(REPORTS_PER_AREA):
            number = area * REPORTS_PER_AREA + position
            use = _large_use(area, position)
            accessor = "secondary" if (use == "pricing") == swapped else "primary"
            if use is None:
                body = f"return order.lines().size() * {number}L;"
            elif use == "overload":
                body = f"var engine = Area{area:02}.rates();\n        return engine.compute({number}L, 20);"
            elif area % 3 == 0:
                body = f"java.util.function.ToLongFunction<Order> f = Area{area:02}.{accessor}()::compute;\n        return f.applyAsLong(order);"
            else:
                body = f"var engine = Area{area:02}.{accessor}();\n        return engine.compute(order);"
            files[f"shop/area{area:02}/Report{number:03}.java"] = f"""package {package};

import shop.Order;

public class Report{number:03} {{
    public long value(Order order) {{
        {body}
    }}

    public String label() {{
        return "compute {number}";
    }}
}}
"""
            if use != "checksum":
                calls.append(f'        System.out.println("R{number:03} " + new {package}.Report{number:03}().value(order));')
    lines = "\n".join(calls)
    files["shop/Main.java"] = f"""package shop;

import java.util.List;

public class Main {{
    public static void main(String[] args) {{
        Order order = new Order(List.of(new Order.Line(2, 150), new Order.Line(1, 700)));
{lines}
    }}
}}
"""
    return files


def callers_of_pricing(large: bool = False) -> set[str]:
    """Types whose code calls Pricing.compute(Order), directly or as a method reference."""
    if large:
        return {f"Report{area * REPORTS_PER_AREA + position:03}" for area in range(AREAS) for position in range(REPORTS_PER_AREA)
                if _large_use(area, position) == "pricing"}
    return {f"Report{i:02}" for i in range(MODULES) if i % 6 in (0, 2, 4)}


def create(root: Path, name: str, errors: bool = False, large: bool = False) -> None:
    for path, text in (large_sources() if large else sources(errors)).items():
        write(root / "src", path, text)
    write(root, ".project", f"""<?xml version="1.0" encoding="UTF-8"?>
<projectDescription>
  <name>{name}</name>
  <buildSpec><buildCommand><name>org.eclipse.jdt.core.javabuilder</name></buildCommand></buildSpec>
  <natures><nature>org.eclipse.jdt.core.javanature</nature></natures>
</projectDescription>
""")
    write(root, ".classpath", """<?xml version="1.0" encoding="UTF-8"?>
<classpath>
  <classpathentry kind="src" path="src"/>
  <classpathentry kind="con" path="org.eclipse.jdt.launching.JRE_CONTAINER"/>
  <classpathentry kind="output" path="bin"/>
</classpath>
""")
    write(root, ".settings/org.eclipse.core.resources.prefs", "eclipse.preferences.version=1\nencoding/<project>=UTF-8\n")
    write(root, ".settings/org.eclipse.jdt.core.prefs", """eclipse.preferences.version=1
org.eclipse.jdt.core.compiler.codegen.targetPlatform=21
org.eclipse.jdt.core.compiler.compliance=21
org.eclipse.jdt.core.compiler.source=21
""")
