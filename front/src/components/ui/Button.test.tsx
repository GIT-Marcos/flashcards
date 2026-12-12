import {render, screen} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import {describe, expect, it, vi} from 'vitest';
import {Button} from './Button';

describe('Button', () => {
    it('renders children and fires onClick once on click', async () => {
        const onClick = vi.fn();
        render(<Button onClick={onClick}>Guardar</Button>);

        const user = userEvent.setup();
        await user.click(screen.getByRole('button', {name: 'Guardar'}));

        expect(onClick).toHaveBeenCalledOnce();
    });

    it('disables itself while loading', () => {
        render(<Button isLoading>Guardar</Button>);

        expect(screen.getByRole('button', {name: 'Guardar'})).toBeDisabled();
    });
});
